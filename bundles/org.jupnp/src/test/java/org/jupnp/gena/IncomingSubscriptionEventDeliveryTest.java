/*
 * Copyright (C) 2011-2026 4th Line GmbH, Switzerland and others
 *
 * The contents of this file are subject to the terms of the
 * Common Development and Distribution License Version 1 or later
 * ("CDDL") (collectively, the "License"). You may not use this file
 * except in compliance with the License. See LICENSE.txt for more
 * information.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 *
 * SPDX-License-Identifier: CDDL-1.0
 */
package org.jupnp.gena;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;
import org.jupnp.UpnpService;
import org.jupnp.data.SampleData;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.Namespace;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.gena.OutgoingSubscribeResponseMessage;
import org.jupnp.model.message.header.CallbackHeader;
import org.jupnp.model.message.header.EventSequenceHeader;
import org.jupnp.model.message.header.NTEventHeader;
import org.jupnp.model.message.header.SubscriptionIdHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;
import org.jupnp.protocol.sync.ReceivingSubscribe;

/**
 * Subscribers of local services that don't answer their events must not hold up the rest of the stack. Events are
 * sent on an executor of their own, one after another for each subscription.
 */
class IncomingSubscriptionEventDeliveryTest {

    /** Upper bound for events that happen at once unless the test fails. */
    static final long WAIT_SECONDS = 30;

    /** The events of a subscription that {@link ReceivingSubscribe} keeps while its subscriber is busy. */
    static final int MAX_PENDING_EVENTS = 64;

    static final StreamResponseMessage OK = new StreamResponseMessage(UpnpResponse.Status.OK);

    @Test
    void protocolExecutorsRunWhileSubscribersDoNotAnswer() throws Exception {
        MockUpnpServiceConfiguration configuration = new MockUpnpServiceConfiguration(false, true);
        int protocolThreads = ((ThreadPoolExecutor) configuration.getSyncProtocolExecutorService()).getCorePoolSize();
        int deliveryThreads = ((ThreadPoolExecutor) configuration.getEventDeliveryExecutor()).getMaximumPoolSize();
        CountDownLatch deliveryThreadsWaiting = new CountDownLatch(Math.min(protocolThreads, deliveryThreads));
        CountDownLatch release = new CountDownLatch(1);
        MockUpnpService upnpService = createUpnpService(configuration, request -> {
            // The subscriber doesn't answer before the end of the test
            deliveryThreadsWaiting.countDown();
            await(release);
            return null;
        });
        try {
            LocalService<?> service = addDevice(upnpService);
            // As many subscriptions as there are protocol threads, each initial event waits for its subscriber
            for (int i = 0; i < protocolThreads; i++) {
                subscribe(upnpService, service, new URL("http://127.0.0.1:8081/subscriber" + i));
            }
            assertTrue(deliveryThreadsWaiting.await(WAIT_SECONDS, TimeUnit.SECONDS));

            CountDownLatch asyncTaskRan = new CountDownLatch(1);
            CountDownLatch syncTaskRan = new CountDownLatch(1);
            configuration.getAsyncProtocolExecutor().execute(asyncTaskRan::countDown);
            configuration.getSyncProtocolExecutorService().execute(syncTaskRan::countDown);
            assertTrue(asyncTaskRan.await(WAIT_SECONDS, TimeUnit.SECONDS));
            assertTrue(syncTaskRan.await(WAIT_SECONDS, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            upnpService.shutdown();
        }
    }

    @Test
    void subscriberThatStopsAnsweringHoldsOneThreadAndGetsItsEventsInOrder() throws Exception {
        CountDownLatch initialEventsSent = new CountDownLatch(2);
        MockUpnpServiceConfiguration configuration = createConfigurationReporting(initialEventsSent);
        // More events than there are threads to send them
        int events = 2 * ((ThreadPoolExecutor) configuration.getEventDeliveryExecutor()).getMaximumPoolSize();
        URL slowCallback = new URL("http://127.0.0.1:8081/slow");
        URL fastCallback = new URL("http://127.0.0.1:8081/fast");
        List<Long> slowSequences = new CopyOnWriteArrayList<>();
        List<Long> fastSequences = new CopyOnWriteArrayList<>();
        AtomicInteger slowEventsInFlight = new AtomicInteger();
        AtomicInteger maxSlowEventsInFlight = new AtomicInteger();
        CountDownLatch slowEventWaiting = new CountDownLatch(1);
        CountDownLatch slowEventsSent = new CountDownLatch(events);
        CountDownLatch fastEventsSent = new CountDownLatch(events);
        CountDownLatch release = new CountDownLatch(1);
        MockUpnpService upnpService = createUpnpService(configuration, request -> {
            long sequence = sequence(request);
            if (request.getUri().toString().equals(fastCallback.toString())) {
                fastSequences.add(sequence);
                if (sequence > 0) {
                    fastEventsSent.countDown();
                }
                return OK;
            }
            maxSlowEventsInFlight.accumulateAndGet(slowEventsInFlight.incrementAndGet(), Math::max);
            try {
                slowSequences.add(sequence);
                if (sequence > 0) {
                    // This subscriber stops answering after its initial event, until it is released
                    slowEventWaiting.countDown();
                    await(release);
                    slowEventsSent.countDown();
                }
                return OK;
            } finally {
                slowEventsInFlight.decrementAndGet();
            }
        });
        try {
            LocalService<?> service = addDevice(upnpService);
            subscribe(upnpService, service, slowCallback);
            subscribe(upnpService, service, fastCallback);
            assertTrue(initialEventsSent.await(WAIT_SECONDS, TimeUnit.SECONDS));

            for (int i = 0; i < events; i++) {
                changeState(service);
            }

            // While the slow subscriber holds one thread, the other one gets all its events
            assertTrue(slowEventWaiting.await(WAIT_SECONDS, TimeUnit.SECONDS));
            assertTrue(fastEventsSent.await(WAIT_SECONDS, TimeUnit.SECONDS));
            assertEquals(List.of(0L, 1L), slowSequences);

            // Then the slow subscriber gets the rest of its events, in order and one at a time
            release.countDown();
            assertTrue(slowEventsSent.await(WAIT_SECONDS, TimeUnit.SECONDS));
            List<Long> allSequences = LongStream.rangeClosed(0, events).boxed().collect(Collectors.toList());
            assertEquals(allSequences, slowSequences);
            assertEquals(allSequences, fastSequences);
            assertEquals(1, maxSlowEventsInFlight.get());
        } finally {
            release.countDown();
            upnpService.shutdown();
        }
    }

    @Test
    void subscriptionEndsWhenItsSubscriberDoesNotKeepUpWithEvents() throws Exception {
        CountDownLatch initialEventSent = new CountDownLatch(1);
        MockUpnpServiceConfiguration configuration = createConfigurationReporting(initialEventSent);
        List<Long> sequences = new CopyOnWriteArrayList<>();
        CountDownLatch eventWaiting = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        MockUpnpService upnpService = createUpnpService(configuration, request -> {
            long sequence = sequence(request);
            sequences.add(sequence);
            if (sequence > 0) {
                eventWaiting.countDown();
                await(release);
            }
            return OK;
        });
        try {
            LocalService<?> service = addDevice(upnpService);
            String sid = subscribe(upnpService, service, new URL("http://127.0.0.1:8081/callback"));
            assertTrue(initialEventSent.await(WAIT_SECONDS, TimeUnit.SECONDS));

            // One event waits for the subscriber, the following ones wait for that one
            changeState(service);
            assertTrue(eventWaiting.await(WAIT_SECONDS, TimeUnit.SECONDS));
            for (int i = 0; i < MAX_PENDING_EVENTS; i++) {
                changeState(service);
            }
            assertNotNull(upnpService.getRegistry().getLocalSubscription(sid));

            // Instead of skipping an event, one more ends the subscription, so that its subscriber subscribes again
            changeState(service);
            assertNull(upnpService.getRegistry().getLocalSubscription(sid));
            assertEquals(UpnpResponse.Status.PRECONDITION_FAILED.getStatusCode(), renew(upnpService, service, sid));

            // The events that were waiting are not sent anymore
            release.countDown();
            ExecutorService executor = configuration.getEventDeliveryExecutor();
            executor.shutdown();
            assertTrue(executor.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS));
            assertEquals(List.of(0L, 1L), sequences);
        } finally {
            release.countDown();
            upnpService.shutdown();
        }
    }

    @Test
    void subscriptionEndsWhenItsEventsCannotBeScheduled() throws Exception {
        ExecutorService rejectingExecutor = Executors.newSingleThreadExecutor();
        rejectingExecutor.shutdown();
        MockUpnpServiceConfiguration configuration = new MockUpnpServiceConfiguration() {
            @Override
            public void executeInitialEvent(Runnable notification) {
                notification.run();
            }

            @Override
            public ExecutorService getEventDeliveryExecutor() {
                return rejectingExecutor;
            }
        };
        List<Long> sequences = new CopyOnWriteArrayList<>();
        MockUpnpService upnpService = createUpnpService(configuration, request -> {
            sequences.add(sequence(request));
            return OK;
        });
        try {
            LocalService<?> service = addDevice(upnpService);
            String sid = subscribe(upnpService, service, new URL("http://127.0.0.1:8081/callback"));
            assertEquals(List.of(0L), sequences);

            // Instead of skipping the event, the subscription ends, so that its subscriber subscribes again
            changeState(service);
            assertNull(upnpService.getRegistry().getLocalSubscription(sid));
            assertEquals(UpnpResponse.Status.PRECONDITION_FAILED.getStatusCode(), renew(upnpService, service, sid));

            changeState(service);
            assertEquals(List.of(0L), sequences);
        } finally {
            upnpService.shutdown();
        }
    }

    @Test
    void subscriptionKeepsTheFirstFourCallbackURLs() throws Exception {
        List<String> notifiedURLs = new CopyOnWriteArrayList<>();
        MockUpnpService upnpService = createUpnpService(new MockUpnpServiceConfiguration(), request -> {
            notifiedURLs.add(request.getUri().toString());
            // Not delivered, so the next callback URL is tried
            return new StreamResponseMessage(UpnpResponse.Status.INTERNAL_SERVER_ERROR);
        });
        try {
            LocalService<?> service = addDevice(upnpService);
            List<URL> callbackURLs = new ArrayList<>();
            for (int i = 1; i <= 6; i++) {
                callbackURLs.add(new URL("http://127.0.0.1:8081/callback" + i));
            }
            String sid = subscribe(upnpService, service, callbackURLs.toArray(new URL[0]));

            List<String> keptURLs = toStrings(callbackURLs.subList(0, 4));
            assertEquals(keptURLs, toStrings(upnpService.getRegistry().getLocalSubscription(sid).getCallbackURLs()));
            assertEquals(keptURLs, notifiedURLs);
        } finally {
            upnpService.shutdown();
        }
    }

    /** Multithreaded, counts down the given latch when the initial event of a subscription has been sent. */
    private static MockUpnpServiceConfiguration createConfigurationReporting(CountDownLatch initialEventsSent) {
        return new MockUpnpServiceConfiguration(false, true) {
            @Override
            public void executeInitialEvent(Runnable notification) {
                super.executeInitialEvent(() -> {
                    try {
                        notification.run();
                    } finally {
                        initialEventsSent.countDown();
                    }
                });
            }
        };
    }

    /** The subscribers answer the event notifications of the stack with the given function. */
    private static MockUpnpService createUpnpService(MockUpnpServiceConfiguration configuration,
            Function<StreamRequestMessage, StreamResponseMessage> subscribers) {
        MockUpnpService upnpService = new MockUpnpService(configuration) {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public StreamResponseMessage send(StreamRequestMessage request) {
                        return subscribers.apply(request);
                    }
                };
            }
        };
        upnpService.startup();
        return upnpService;
    }

    private static LocalService<?> addDevice(UpnpService upnpService) throws Exception {
        LocalDevice device = GenaSampleData.createTestDevice(GenaSampleData.LocalTestService.class);
        upnpService.getRegistry().addDevice(device);
        return SampleData.getFirstService(device);
    }

    /** Subscribes like a remote subscriber, which receives the response, so the initial event is sent. */
    private static String subscribe(UpnpService upnpService, LocalService<?> service, URL... callbackURLs) {
        Namespace namespace = upnpService.getConfiguration().getNamespace();
        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.SUBSCRIBE,
                namespace.getEventSubscriptionPath(service));
        request.getHeaders().add(UpnpHeader.Type.CALLBACK, new CallbackHeader(List.of(callbackURLs)));
        request.getHeaders().add(UpnpHeader.Type.NT, new NTEventHeader());
        ReceivingSubscribe protocol = new ReceivingSubscribe(upnpService, request);
        protocol.run();
        OutgoingSubscribeResponseMessage response = protocol.getOutputMessage();
        assertEquals(UpnpResponse.Status.OK.getStatusCode(), response.getOperation().getStatusCode());
        protocol.responseSent(response);
        return response.getHeaders().getFirstHeader(UpnpHeader.Type.SID, SubscriptionIdHeader.class).getValue();
    }

    private static int renew(UpnpService upnpService, LocalService<?> service, String sid) {
        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.SUBSCRIBE,
                upnpService.getConfiguration().getNamespace().getEventSubscriptionPath(service));
        request.getHeaders().add(UpnpHeader.Type.SID, new SubscriptionIdHeader(sid));
        ReceivingSubscribe protocol = new ReceivingSubscribe(upnpService, request);
        protocol.run();
        return protocol.getOutputMessage().getOperation().getStatusCode();
    }

    private static void changeState(LocalService<?> service) {
        service.getManager().getPropertyChangeSupport().firePropertyChange("Status", false, true);
    }

    private static long sequence(StreamRequestMessage request) {
        return request.getHeaders().getFirstHeader(UpnpHeader.Type.SEQ, EventSequenceHeader.class).getValue()
                .getValue();
    }

    private static List<String> toStrings(List<URL> urls) {
        return urls.stream().map(URL::toString).collect(Collectors.toList());
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
