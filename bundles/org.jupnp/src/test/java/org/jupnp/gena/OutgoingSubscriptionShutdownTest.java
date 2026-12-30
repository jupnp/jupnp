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

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.RemoteGENASubscription;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.types.UDN;
import org.jupnp.registry.DefaultRegistryListener;
import org.jupnp.registry.Registry;
import org.jupnp.registry.RegistryImpl;
import org.jupnp.registry.RegistryMaintainer;
import org.jupnp.transport.RouterException;

/**
 * The device of an outgoing subscription decides how long its unsubscribe request takes, one that doesn't answer
 * keeps it waiting until the stream client gives up. Shutting down the registry must not add up these waits.
 */
class OutgoingSubscriptionShutdownTest {

    private static final int SUBSCRIPTIONS = 6;

    @Test
    void unsubscribesFromAllDevicesAtTheSameTime() {
        CountDownLatch allRequestsSent = new CountDownLatch(SUBSCRIPTIONS);
        AtomicBoolean sentInTurn = new AtomicBoolean();
        List<String> unsubscribed = new CopyOnWriteArrayList<>();
        MockUpnpService upnpService = createUpnpService(msg -> {
            unsubscribed.add(msg.getHeaders().getFirstHeader("SID"));
            // No device answers before every other device has its request as well
            allRequestsSent.countDown();
            try {
                if (sentInTurn.get() || !allRequestsSent.await(5, TimeUnit.SECONDS)) {
                    sentInTurn.set(true);
                }
            } catch (InterruptedException e) {
                throw new RouterException("Sending stream request was interrupted", e);
            }
            return null;
        });
        upnpService.startup();

        RemoteDevice device = SampleData.createRemoteDevice();
        upnpService.getRegistry().addDevice(device);
        List<String> ended = new CopyOnWriteArrayList<>();
        for (int i = 0; i < SUBSCRIPTIONS; i++) {
            upnpService.getRegistry()
                    .addRemoteSubscription(new TestSubscription(SampleData.getFirstService(device), "uuid:" + i) {
                        @Override
                        public void ended(CancelReason reason, UpnpResponse responseStatus) {
                            ended.add(getSubscriptionId() + " " + reason);
                        }
                    });
        }

        upnpService.shutdown();

        assertFalse(sentInTurn.get(), "An unsubscribe request waited for the answer to another one");
        assertEquals(SUBSCRIPTIONS, unsubscribed.size());
        assertEquals(SUBSCRIPTIONS, ended.size());
        for (int i = 0; i < SUBSCRIPTIONS; i++) {
            assertTrue(unsubscribed.contains("uuid:" + i));
            assertTrue(ended.contains("uuid:" + i + " " + CancelReason.UNSUBSCRIBE_FAILED));
            assertNull(upnpService.getRegistry().getRemoteSubscription("uuid:" + i));
        }
    }

    /**
     * Neither the number of threads nor the duration of the shutdown grows with the number of subscriptions.
     */
    @Test
    void limitsThreadsAndTimeOfManyUnansweredRequests() {
        int subscriptions = 200;
        UnansweredUpnpService upnpService = new UnansweredUpnpService(new MockUpnpServiceConfiguration());
        upnpService.startup();
        RemoteDevice device = SampleData.createRemoteDevice();
        Registry registry = upnpService.getRegistry();
        registry.addDevice(device);
        List<CancelReason> ended = new CopyOnWriteArrayList<>();
        for (int i = 0; i < subscriptions; i++) {
            registry.addRemoteSubscription(new TestSubscription(SampleData.getFirstService(device), "uuid:" + i) {
                @Override
                public void ended(CancelReason reason, UpnpResponse responseStatus) {
                    ended.add(reason);
                }
            });
        }

        assertTimeoutPreemptively(Duration.ofSeconds(5), registry::shutdown);

        assertEquals(16, upnpService.maxPending.get());
        assertEquals(0, upnpService.pending.get());
        assertEquals(Collections.nCopies(subscriptions, CancelReason.UNSUBSCRIBE_FAILED), ended);
        assertNull(registry.getRemoteSubscription("uuid:0"));
    }

    /**
     * The executors are shut down after the registry, and drop the tasks that are still in their queue then.
     */
    @Test
    void endsSubscriptionsWithoutExecutorOfListeners() {
        int subscriptions = 200;
        AtomicInteger dropped = new AtomicInteger();
        UnansweredUpnpService upnpService = new UnansweredUpnpService(new MockUpnpServiceConfiguration() {
            @Override
            public Executor getRegistryListenerExecutor() {
                return task -> dropped.incrementAndGet();
            }
        });
        upnpService.startup();
        RemoteDevice device = SampleData.createRemoteDevice();
        Registry registry = upnpService.getRegistry();
        registry.addDevice(device);
        List<String> ended = new CopyOnWriteArrayList<>();
        AtomicBoolean failed = new AtomicBoolean();
        for (int i = 0; i < subscriptions; i++) {
            registry.addRemoteSubscription(new TestSubscription(SampleData.getFirstService(device), "uuid:" + i) {
                @Override
                public void ended(CancelReason reason, UpnpResponse responseStatus) {
                    ended.add(getSubscriptionId() + " " + reason);
                    if (!failed.getAndSet(true)) {
                        throw new IllegalStateException("Must not keep the others from being ended");
                    }
                }
            });
        }

        assertTimeoutPreemptively(Duration.ofSeconds(5), registry::shutdown);

        // Only the requests in progress, one per thread, end their subscriptions with the executor
        assertEquals(subscriptions - 16, ended.size());
        assertTrue(ended.stream().allMatch(end -> end.endsWith(" " + CancelReason.UNSUBSCRIBE_FAILED)));
        assertEquals(ended.size(), new HashSet<>(ended).size());
    }

    @Test
    void endsSubscriptionEstablishedWhileUnsubscribing() {
        List<String> unsubscribed = new CopyOnWriteArrayList<>();
        List<String> ended = new CopyOnWriteArrayList<>();
        RemoteDevice device = SampleData.createRemoteDevice();
        MockUpnpService[] upnpService = new MockUpnpService[1];
        upnpService[0] = createUpnpService(msg -> {
            unsubscribed.add(msg.getHeaders().getFirstHeader("SID"));
            // The answer to a subscribe request arrives after the shutdown has started to unsubscribe
            upnpService[0].getRegistry()
                    .addRemoteSubscription(new TestSubscription(SampleData.getFirstService(device), "uuid:late") {
                        @Override
                        public void ended(CancelReason reason, UpnpResponse responseStatus) {
                            ended.add(getSubscriptionId() + " " + reason);
                        }
                    });
            return null;
        });
        upnpService[0].startup();
        upnpService[0].getRegistry().addDevice(device);
        upnpService[0].getRegistry()
                .addRemoteSubscription(new TestSubscription(SampleData.getFirstService(device), "uuid:0"));

        upnpService[0].shutdown();

        // It is ended for its callback, but without another request as the lock is held by then
        assertEquals(List.of("uuid:0"), unsubscribed);
        assertEquals(List.of("uuid:late " + CancelReason.UNSUBSCRIBE_FAILED), ended);
        assertNull(upnpService[0].getRegistry().getRemoteSubscription("uuid:late"));
    }

    @Test
    void unsubscribesOnShutdownByListenerHoldingRegistryLock() throws Exception {
        List<String> unsubscribed = new CopyOnWriteArrayList<>();
        List<String> ended = new CopyOnWriteArrayList<>();
        MockUpnpService upnpService = createUpnpService(msg -> {
            unsubscribed.add(msg.getHeaders().getFirstHeader("SID"));
            return null;
        });
        upnpService.startup();

        RemoteDevice device = SampleData.createRemoteDevice();
        upnpService.getRegistry().addDevice(device);
        for (int i = 0; i < 2; i++) {
            upnpService.getRegistry()
                    .addRemoteSubscription(new TestSubscription(SampleData.getFirstService(device), "uuid:" + i) {
                        @Override
                        public void ended(CancelReason reason, UpnpResponse responseStatus) {
                            ended.add(getSubscriptionId() + " " + reason);
                        }
                    });
        }

        // The mock configuration has no executors, this listener is called by the thread that changes the registry
        RemoteDevice otherDevice = new RemoteDevice(new RemoteDeviceIdentity(UDN.valueOf("uuid:other-device"), 1800,
                SampleData.getLocalBaseURL(), null, SampleData.getLocalBaseAddress()));
        upnpService.getRegistry().addDevice(otherDevice);
        upnpService.getRegistry().addListener(new DefaultRegistryListener() {
            @Override
            public void remoteDeviceRemoved(Registry registry, RemoteDevice device) {
                upnpService.shutdown();
            }
        });
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> upnpService.getRegistry().removeDevice(otherDevice));

        assertEquals(2, unsubscribed.size());
        assertEquals(2, ended.size());
        for (int i = 0; i < 2; i++) {
            assertTrue(ended.contains("uuid:" + i + " " + CancelReason.UNSUBSCRIBE_FAILED));
            assertNull(upnpService.getRegistry().getRemoteSubscription("uuid:" + i));
        }
    }

    @Test
    void interruptedShutdownAbortsUnsubscribeRequests() throws Exception {
        CountDownLatch allRequestsSent = new CountDownLatch(SUBSCRIPTIONS);
        CountDownLatch allEnded = new CountDownLatch(SUBSCRIPTIONS);
        CountDownLatch never = new CountDownLatch(1);
        MockUpnpService upnpService = createUpnpService(msg -> {
            allRequestsSent.countDown();
            try {
                never.await();
            } catch (InterruptedException e) {
                throw new RouterException("Sending stream request was interrupted", e);
            }
            return null;
        });
        upnpService.startup();

        RemoteDevice device = SampleData.createRemoteDevice();
        upnpService.getRegistry().addDevice(device);
        List<CancelReason> ended = new CopyOnWriteArrayList<>();
        for (int i = 0; i < SUBSCRIPTIONS; i++) {
            upnpService.getRegistry()
                    .addRemoteSubscription(new TestSubscription(SampleData.getFirstService(device), "uuid:" + i) {
                        @Override
                        public void ended(CancelReason reason, UpnpResponse responseStatus) {
                            ended.add(reason);
                            allEnded.countDown();
                        }
                    });
        }

        Thread shutdown = new Thread(upnpService::shutdown);
        shutdown.start();
        assertTrue(allRequestsSent.await(5, TimeUnit.SECONDS));
        shutdown.interrupt();
        shutdown.join(5000);

        assertFalse(shutdown.isAlive());
        assertTrue(allEnded.await(5, TimeUnit.SECONDS));
        assertEquals(SUBSCRIPTIONS, ended.size());
        assertTrue(ended.stream().allMatch(reason -> reason == CancelReason.UNSUBSCRIBE_FAILED));
    }

    interface UnsubscribeHandler {
        StreamResponseMessage unsubscribe(StreamRequestMessage msg) throws RouterException;
    }

    private static MockUpnpService createUpnpService(UnsubscribeHandler handler) {
        return new MockUpnpService() {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public StreamResponseMessage send(StreamRequestMessage msg) throws RouterException {
                        assertEquals(UpnpRequest.Method.UNSUBSCRIBE, msg.getOperation().getMethod());
                        return handler.unsubscribe(msg);
                    }
                };
            }
        };
    }

    /**
     * No device answers an unsubscribe request, and the registry stops waiting after a second.
     */
    static class UnansweredUpnpService extends MockUpnpService {

        final AtomicInteger pending = new AtomicInteger();
        final AtomicInteger maxPending = new AtomicInteger();
        private final CountDownLatch never = new CountDownLatch(1);
        private final Registry registry = new RegistryImpl(this) {
            @Override
            protected int getUnsubscribeTimeoutSeconds() {
                return 1;
            }

            @Override
            protected RegistryMaintainer createRegistryMaintainer() {
                return null;
            }
        };

        UnansweredUpnpService(MockUpnpServiceConfiguration configuration) {
            super(configuration);
        }

        @Override
        public Registry getRegistry() {
            return registry;
        }

        @Override
        protected MockRouter createRouter() {
            return new MockRouter(getConfiguration(), getProtocolFactory()) {
                @Override
                public StreamResponseMessage send(StreamRequestMessage msg) throws RouterException {
                    maxPending.accumulateAndGet(pending.incrementAndGet(), Math::max);
                    try {
                        never.await();
                    } catch (InterruptedException e) {
                        throw new RouterException("Sending stream request was interrupted", e);
                    } finally {
                        pending.decrementAndGet();
                    }
                    return null;
                }
            };
        }
    }

    static class TestSubscription extends RemoteGENASubscription {

        TestSubscription(RemoteService service, String subscriptionId) {
            super(service, 1800);
            setSubscriptionId(subscriptionId);
            setActualSubscriptionDurationSeconds(1800);
        }

        @Override
        public void ended(CancelReason reason, UpnpResponse responseStatus) {
        }

        @Override
        public void failed(UpnpResponse responseStatus) {
        }

        @Override
        public void established() {
        }

        @Override
        public void eventReceived() {
        }

        @Override
        public void eventsMissed(int numberOfMissedEvents) {
        }

        @Override
        public void invalidMessage(UnsupportedDataException e) {
        }
    }
}
