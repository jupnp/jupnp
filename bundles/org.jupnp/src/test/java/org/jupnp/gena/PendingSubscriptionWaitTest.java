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

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.controlpoint.ControlPointImpl;
import org.jupnp.data.SampleData;
import org.jupnp.data.SampleDeviceRoot;
import org.jupnp.data.SampleServiceOne;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.RemoteGENASubscription;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.gena.IncomingEventRequestMessage;
import org.jupnp.model.message.gena.OutgoingEventRequestMessage;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.state.StateVariableValue;
import org.jupnp.model.types.ServiceId;
import org.jupnp.model.types.UDAServiceId;
import org.jupnp.model.types.UDN;
import org.jupnp.model.types.UnsignedIntegerFourBytes;
import org.jupnp.protocol.ReceivingSync;
import org.jupnp.registry.Registry;
import org.jupnp.registry.RegistryImpl;
import org.jupnp.registry.RegistryMaintainer;
import org.jupnp.util.URIUtil;

class PendingSubscriptionWaitTest {

    private static final int EVENTS = 16;

    // The number of events with an unknown subscription identifier which wait for one pending subscription
    private static final int WAITERS = 2;

    // Longer than any test runs: an event that waits does so until the test ends the pending subscription
    private static final long NO_WAIT_TIMEOUT = TimeUnit.MINUTES.toNanos(10);

    private static final UDN OTHER_UDN = new UDN("MY-DEVICE-OTHER");
    private static final ServiceId OTHER_SERVICE_ID = new UDAServiceId("MY-SERVICE-OTHER");

    @Test
    void eventThatOvertakesTheSubscribeResponseFindsItsSubscription() throws Exception {
        MockUpnpService upnpService = startUpnpService(NO_WAIT_TIMEOUT);
        Registry registry = upnpService.getRegistry();
        RemoteGENASubscription subscription = createSubscription();
        try {
            registry.registerPendingRemoteSubscription(subscription);
            FutureTask<RemoteGENASubscription> event = new FutureTask<>(
                    () -> registry.getWaitRemoteSubscription("uuid:1234", subscription.getService()));
            Thread thread = new Thread(event);
            thread.start();
            awaitWaiting(thread);

            subscription.setSubscriptionId("uuid:1234");
            subscription.setActualSubscriptionDurationSeconds(1800);
            registry.addRemoteSubscription(subscription);
            registry.unregisterPendingRemoteSubscription(subscription);

            assertSame(subscription, event.get(30, TimeUnit.SECONDS));
        } finally {
            registry.unregisterPendingRemoteSubscription(subscription);
            upnpService.shutdown();
        }
    }

    @Test
    void eventsWithUnknownSubscriptionIdsDoNotAllWaitForAPendingSubscription() throws Exception {
        MockUpnpService upnpService = startUpnpService(NO_WAIT_TIMEOUT);
        Registry registry = upnpService.getRegistry();
        RemoteGENASubscription subscription = createSubscription();
        ExecutorService executor = Executors.newCachedThreadPool();
        try {
            registry.registerPendingRemoteSubscription(subscription);
            final AtomicInteger returned = new AtomicInteger();
            final CountDownLatch notWaiting = new CountDownLatch(EVENTS - WAITERS);
            List<Future<RemoteGENASubscription>> events = new ArrayList<>();
            for (int i = 0; i < EVENTS; i++) {
                events.add(executor.submit(() -> {
                    RemoteGENASubscription found = registry.getWaitRemoteSubscription("uuid:unknown",
                            subscription.getService());
                    returned.incrementAndGet();
                    notWaiting.countDown();
                    return found;
                }));
            }

            // A few events per pending subscription wait, all others are told at once that there is no subscription
            assertTrue(notWaiting.await(30, TimeUnit.SECONDS));
            assertEquals(EVENTS - WAITERS, returned.get());

            registry.unregisterPendingRemoteSubscription(subscription);
            for (Future<RemoteGENASubscription> event : events) {
                assertNull(event.get(30, TimeUnit.SECONDS));
            }
        } finally {
            registry.unregisterPendingRemoteSubscription(subscription);
            executor.shutdownNow();
            upnpService.shutdown();
        }
    }

    @Test
    void pendingEventWaitEndsEvenIfSubscribeIsStillOutstanding() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();
        RemoteGENASubscription subscription = createSubscription();
        try {
            registry.registerPendingRemoteSubscription(subscription);
            assertTimeoutPreemptively(Duration.ofSeconds(5),
                    () -> assertNull(registry.getWaitRemoteSubscription("uuid:1234", subscription.getService())));
        } finally {
            registry.unregisterPendingRemoteSubscription(subscription);
            upnpService.shutdown();
        }
    }

    @Test
    void earlyEventOnlyWaitsForItsOwnService() throws Exception {
        MockUpnpService upnpService = startUpnpService(NO_WAIT_TIMEOUT);
        Registry registry = upnpService.getRegistry();
        RemoteGENASubscription subscription = createSubscription();
        RemoteGENASubscription unrelated = createUnrelatedSubscription();
        try {
            registry.registerPendingRemoteSubscription(subscription);
            // Would wait until the pending subscription ends if it waited for the subscription of another service
            assertTimeoutPreemptively(Duration.ofSeconds(30),
                    () -> assertNull(registry.getWaitRemoteSubscription("uuid:1234", unrelated.getService())));

            subscription.setSubscriptionId("uuid:1234");
            subscription.setActualSubscriptionDurationSeconds(1800);
            registry.addRemoteSubscription(subscription);
            assertNull(registry.getWaitRemoteSubscription("uuid:1234", unrelated.getService()));
        } finally {
            registry.unregisterPendingRemoteSubscription(subscription);
            upnpService.shutdown();
        }
    }

    /**
     * The publisher terminates a subscription when the subscriber rejects its event as "412 Precondition Failed", so
     * the initial event of a subscription which is still pending must not get that response just because other
     * events already wait for the pending subscription.
     */
    @Test
    void eventThatCannotWaitForPendingSubscriptionIsNotRejectedAsInvalid() throws Exception {
        MockUpnpService upnpService = startUpnpService(NO_WAIT_TIMEOUT);
        Registry registry = upnpService.getRegistry();
        RemoteDevice device = SampleData.createRemoteDevice();
        registry.addDevice(device);
        TestSubscription subscription = new TestSubscription(SampleData.getFirstService(device));
        List<Thread> threads = new ArrayList<>();
        try {
            registry.registerPendingRemoteSubscription(subscription);

            // Events with made-up subscription identifiers take all places to wait for the pending subscription
            List<ReceivingSync> forgedEvents = new ArrayList<>();
            for (int i = 0; i < WAITERS; i++) {
                ReceivingSync forgedEvent = upnpService.getProtocolFactory()
                        .createReceivingSync(createEventRequest(upnpService, subscription, "uuid:forged-" + i, 0));
                forgedEvents.add(forgedEvent);
                Thread thread = new Thread(forgedEvent);
                threads.add(thread);
                thread.start();
                awaitWaiting(thread);
            }

            // The initial event arrives before the response to the SUBSCRIBE request has been processed
            assertEquals(UpnpResponse.Status.SERVICE_UNAVAILABLE.getStatusCode(),
                    receiveEvent(upnpService, subscription, "uuid:1234", 0));

            subscription.setSubscriptionId("uuid:1234");
            subscription.setActualSubscriptionDurationSeconds(1800);
            registry.addRemoteSubscription(subscription);
            registry.unregisterPendingRemoteSubscription(subscription);

            // No subscription is pending anymore, the made-up subscription identifiers are known to be invalid
            for (int i = 0; i < WAITERS; i++) {
                threads.get(i).join(TimeUnit.SECONDS.toMillis(30));
                assertFalse(threads.get(i).isAlive());
                assertEquals(UpnpResponse.Status.PRECONDITION_FAILED.getStatusCode(),
                        forgedEvents.get(i).getOutputMessage().getOperation().getStatusCode());
            }

            // The initial event is lost, but the subscription is not: the next event is delivered
            assertTrue(subscription.sequences.isEmpty());
            assertEquals(UpnpResponse.Status.OK.getStatusCode(),
                    receiveEvent(upnpService, subscription, "uuid:1234", 1));
            assertEquals(Collections.singletonList(1L), subscription.sequences);
        } finally {
            registry.unregisterPendingRemoteSubscription(subscription);
            for (Thread thread : threads) {
                thread.join(TimeUnit.SECONDS.toMillis(30));
            }
            upnpService.shutdown();
        }
    }

    @Test
    void eventThatGaveUpWaitingForPendingSubscriptionIsNotRejectedAsInvalid() throws Exception {
        MockUpnpService upnpService = startUpnpService(0);
        Registry registry = upnpService.getRegistry();
        RemoteDevice device = SampleData.createRemoteDevice();
        registry.addDevice(device);
        TestSubscription subscription = new TestSubscription(SampleData.getFirstService(device));
        try {
            registry.registerPendingRemoteSubscription(subscription);
            assertEquals(UpnpResponse.Status.SERVICE_UNAVAILABLE.getStatusCode(),
                    receiveEvent(upnpService, subscription, "uuid:1234", 0));
        } finally {
            registry.unregisterPendingRemoteSubscription(subscription);
            upnpService.shutdown();
        }
    }

    @Test
    void eventWithUnknownSubscriptionIdIsRejectedAsInvalidWithoutPendingSubscription() throws Exception {
        MockUpnpService upnpService = startUpnpService(NO_WAIT_TIMEOUT);
        Registry registry = upnpService.getRegistry();
        RemoteDevice device = SampleData.createRemoteDevice();
        registry.addDevice(device);
        TestSubscription subscription = new TestSubscription(SampleData.getFirstService(device));
        try {
            assertEquals(UpnpResponse.Status.PRECONDITION_FAILED.getStatusCode(),
                    receiveEvent(upnpService, subscription, "uuid:unknown", 0));

            // Also if the subscription of another service is pending
            RemoteGENASubscription unrelated = createUnrelatedSubscription();
            registry.registerPendingRemoteSubscription(unrelated);
            try {
                assertEquals(UpnpResponse.Status.PRECONDITION_FAILED.getStatusCode(),
                        receiveEvent(upnpService, subscription, "uuid:unknown", 0));
            } finally {
                registry.unregisterPendingRemoteSubscription(unrelated);
            }
        } finally {
            upnpService.shutdown();
        }
    }

    @Test
    void waitingEventIsDeliveredOnceItsSubscriptionIsRegistered() throws Exception {
        MockUpnpService upnpService = startUpnpService(NO_WAIT_TIMEOUT);
        Registry registry = upnpService.getRegistry();
        RemoteDevice device = SampleData.createRemoteDevice();
        registry.addDevice(device);
        TestSubscription subscription = new TestSubscription(SampleData.getFirstService(device));
        ReceivingSync event = upnpService.getProtocolFactory()
                .createReceivingSync(createEventRequest(upnpService, subscription, "uuid:1234", 0));
        Thread thread = new Thread(event);
        try {
            registry.registerPendingRemoteSubscription(subscription);
            thread.start();
            awaitWaiting(thread);

            subscription.setSubscriptionId("uuid:1234");
            subscription.setActualSubscriptionDurationSeconds(1800);
            registry.addRemoteSubscription(subscription);
            registry.unregisterPendingRemoteSubscription(subscription);

            thread.join(TimeUnit.SECONDS.toMillis(30));
            assertFalse(thread.isAlive());
            assertEquals(UpnpResponse.Status.OK.getStatusCode(),
                    event.getOutputMessage().getOperation().getStatusCode());
            assertEquals(Collections.singletonList(0L), subscription.sequences);
        } finally {
            registry.unregisterPendingRemoteSubscription(subscription);
            thread.join(TimeUnit.SECONDS.toMillis(30));
            upnpService.shutdown();
        }
    }

    /**
     * The callback path of an event only names the device UDN and the service ID. A registered device graph can be
     * replaced while the subscriptions to its services are kept, so a subscription can refer to another instance of
     * its service than the callback resource does.
     */
    @Test
    void eventIsMatchedToTheSubscriptionsOfItsServiceByDeviceUdnAndServiceId() throws Exception {
        MockUpnpService upnpService = startUpnpService(0);
        Registry registry = upnpService.getRegistry();
        RemoteDevice device = SampleData.createRemoteDevice();
        registry.addDevice(device);
        RemoteService callbackService = SampleData.getFirstService(device);
        TestSubscription sameService = addEstablishedSubscription(registry,
                SampleData.getFirstService(SampleData.createRemoteDevice()), "uuid:same-service");
        TestSubscription otherDevice = addEstablishedSubscription(registry,
                createService(OTHER_UDN, callbackService.getServiceId()), "uuid:other-device");
        TestSubscription otherService = addEstablishedSubscription(registry,
                createService(device.getIdentity().getUdn(), OTHER_SERVICE_ID), "uuid:other-service");
        RemoteGENASubscription pending = createSubscription();
        try {
            assertNotSame(callbackService, sameService.getService());
            assertEquals(UpnpResponse.Status.OK.getStatusCode(),
                    receiveEvent(upnpService, callbackService, "uuid:same-service", 0));
            assertEquals(Collections.singletonList(0L), sameService.sequences);
            assertEquals(UpnpResponse.Status.INTERNAL_SERVER_ERROR.getStatusCode(),
                    receiveUnreadableEvent(upnpService, callbackService, "uuid:same-service"));
            assertEquals(1, sameService.invalidMessages.size());

            // A subscription to a service with another device UDN or service ID is not told about these events
            for (TestSubscription other : Arrays.asList(otherDevice, otherService)) {
                assertEquals(UpnpResponse.Status.PRECONDITION_FAILED.getStatusCode(),
                        receiveEvent(upnpService, callbackService, other.getSubscriptionId(), 0));
                assertEquals(UpnpResponse.Status.INTERNAL_SERVER_ERROR.getStatusCode(),
                        receiveUnreadableEvent(upnpService, callbackService, other.getSubscriptionId()));
                assertTrue(other.sequences.isEmpty());
                assertTrue(other.invalidMessages.isEmpty());
            }

            // While a subscription to another instance of the service is pending, an event might be its initial event
            registry.registerPendingRemoteSubscription(pending);
            assertEquals(UpnpResponse.Status.SERVICE_UNAVAILABLE.getStatusCode(),
                    receiveEvent(upnpService, callbackService, "uuid:unknown", 0));
        } finally {
            registry.unregisterPendingRemoteSubscription(pending);
            upnpService.shutdown();
        }
    }

    @Test
    void earlyEventWaitsForAPendingSubscriptionToAnotherInstanceOfItsService() throws Exception {
        MockUpnpService upnpService = startUpnpService(NO_WAIT_TIMEOUT);
        Registry registry = upnpService.getRegistry();
        RemoteGENASubscription subscription = createSubscription();
        RemoteService callbackService = SampleData.getFirstService(SampleData.createRemoteDevice());
        try {
            registry.registerPendingRemoteSubscription(subscription);
            FutureTask<RemoteGENASubscription> event = new FutureTask<>(
                    () -> registry.getWaitRemoteSubscription("uuid:1234", callbackService));
            Thread thread = new Thread(event);
            thread.start();
            awaitWaiting(thread);

            subscription.setSubscriptionId("uuid:1234");
            subscription.setActualSubscriptionDurationSeconds(1800);
            registry.addRemoteSubscription(subscription);
            registry.unregisterPendingRemoteSubscription(subscription);

            assertSame(subscription, event.get(30, TimeUnit.SECONDS));
        } finally {
            registry.unregisterPendingRemoteSubscription(subscription);
            upnpService.shutdown();
        }
    }

    /**
     * The lookup that a {@link Registry} implementation inherits if it only implements the lookup without a service.
     */
    @Test
    void defaultLookupMatchesTheServiceByDeviceUdnAndServiceId() throws Exception {
        RemoteGENASubscription subscription = createSubscription();
        Registry registry = (Registry) Proxy.newProxyInstance(Registry.class.getClassLoader(),
                new Class<?>[] { Registry.class }, (proxy, method, args) -> {
                    if (method.isDefault()) {
                        return MethodHandles.privateLookupIn(Registry.class, MethodHandles.lookup())
                                .unreflectSpecial(method, Registry.class).bindTo(proxy).invokeWithArguments(args);
                    }
                    if (method.getName().equals("getWaitRemoteSubscription")) {
                        return subscription;
                    }
                    throw new UnsupportedOperationException(method.toString());
                });

        assertSame(subscription, registry.getWaitRemoteSubscription("uuid:1234",
                SampleData.getFirstService(SampleData.createRemoteDevice())));
        assertNull(registry.getWaitRemoteSubscription("uuid:1234",
                createService(OTHER_UDN, SampleServiceOne.getThisServiceId())));
        assertNull(registry.getWaitRemoteSubscription("uuid:1234",
                createService(SampleDeviceRoot.getRootUDN(), OTHER_SERVICE_ID)));
    }

    /**
     * @return A started service whose registry lets events wait the given time for a pending subscription.
     */
    private static MockUpnpService startUpnpService(final long pendingEventWaitNanos) {
        MockUpnpService upnpService = new MockUpnpService() {
            @Override
            public void startup() {
                super.startup();
                registry = new RegistryImpl(this) {
                    @Override
                    protected RegistryMaintainer createRegistryMaintainer() {
                        return null;
                    }

                    @Override
                    protected long getPendingEventWaitNanos() {
                        return pendingEventWaitNanos;
                    }
                };
                controlPoint = new ControlPointImpl(configuration, protocolFactory, registry);
            }
        };
        upnpService.startup();
        return upnpService;
    }

    private static void awaitWaiting(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (thread.getState() != Thread.State.TIMED_WAITING) {
            assertTrue(thread.isAlive());
            assertTrue(System.nanoTime() < deadline);
            Thread.sleep(10);
        }
    }

    private static int receiveEvent(MockUpnpService upnpService, RemoteGENASubscription subscription,
            String subscriptionId, long sequence) throws Exception {
        ReceivingSync event = upnpService.getProtocolFactory()
                .createReceivingSync(createEventRequest(upnpService, subscription, subscriptionId, sequence));
        event.run();
        return event.getOutputMessage().getOperation().getStatusCode();
    }

    /**
     * @return The response status to an event that arrives at the callback resource of the given service.
     */
    private static int receiveEvent(MockUpnpService upnpService, RemoteService callbackService, String subscriptionId,
            long sequence) throws Exception {
        return receiveEvent(upnpService, new TestSubscription(callbackService), subscriptionId, sequence);
    }

    /**
     * @return The response status to an event with a body that can't be read, which arrives at the callback resource
     *         of the given service.
     */
    private static int receiveUnreadableEvent(MockUpnpService upnpService, RemoteService callbackService,
            String subscriptionId) throws Exception {
        StreamRequestMessage request = createEventRequest(upnpService, new TestSubscription(callbackService),
                subscriptionId, 0);
        request.setBody("No property set");
        ReceivingSync event = upnpService.getProtocolFactory().createReceivingSync(request);
        event.run();
        return event.getOutputMessage().getOperation().getStatusCode();
    }

    private static StreamRequestMessage createEventRequest(MockUpnpService upnpService,
            RemoteGENASubscription subscription, String subscriptionId, long sequence) {
        RemoteService service = subscription.getService();
        // Only the publisher knows the subscription identifier before the SUBSCRIBE response has been processed
        RemoteGENASubscription publisherSubscription = new TestSubscription(service);
        publisherSubscription.setSubscriptionId(subscriptionId);

        List<StateVariableValue> values = Arrays.asList(
                new StateVariableValue(service.getStateVariable("Status"), false),
                new StateVariableValue(service.getStateVariable("Target"), true));
        OutgoingEventRequestMessage outgoing = new OutgoingEventRequestMessage(publisherSubscription,
                URIUtil.toURL(URI.create("http://10.0.0.123/this/is/ignored/anyway")),
                new UnsignedIntegerFourBytes(sequence), values);
        outgoing.getOperation().setUri(upnpService.getConfiguration().getNamespace().getEventCallbackPath(service));
        upnpService.getConfiguration().getGenaEventProcessor().writeBody(outgoing);

        return new IncomingEventRequestMessage(outgoing, service);
    }

    private RemoteGENASubscription createSubscription() throws Exception {
        return new TestSubscription(SampleData.getFirstService(SampleData.createRemoteDevice()));
    }

    /**
     * @return A subscription to a service with another device UDN and service ID than {@link #createSubscription()}.
     */
    private RemoteGENASubscription createUnrelatedSubscription() {
        return new TestSubscription(SampleData.createRemoteDevice().getEmbeddedDevices()[0].getServices()[0]);
    }

    /**
     * @return The service of a new root device like the one of {@link SampleData#createRemoteDevice()}, with the
     *         given device UDN and service ID.
     */
    private static RemoteService createService(UDN udn, ServiceId serviceId) {
        RemoteService service = new SampleServiceOne() {
            @Override
            public ServiceId getServiceId() {
                return serviceId;
            }
        }.newInstanceRemote(SampleData.getRemoteServiceConstructor());
        new SampleDeviceRoot(new RemoteDeviceIdentity(udn, SampleData.createRemoteDeviceIdentity()), service, null)
                .newInstance(SampleData.getRemoteDeviceConstructor());
        return service;
    }

    private static TestSubscription addEstablishedSubscription(Registry registry, RemoteService service,
            String subscriptionId) {
        TestSubscription subscription = new TestSubscription(service);
        subscription.setSubscriptionId(subscriptionId);
        subscription.setActualSubscriptionDurationSeconds(1800);
        registry.addRemoteSubscription(subscription);
        return subscription;
    }

    private static class TestSubscription extends RemoteGENASubscription {

        final List<Long> sequences = new CopyOnWriteArrayList<>();
        final List<UnsupportedDataException> invalidMessages = new CopyOnWriteArrayList<>();

        TestSubscription(RemoteService service) {
            super(service, 1800);
        }

        @Override
        public void failed(UpnpResponse responseStatus) {
        }

        @Override
        public void ended(CancelReason reason, UpnpResponse responseStatus) {
        }

        @Override
        public void eventsMissed(int numberOfMissedEvents) {
        }

        @Override
        public void established() {
        }

        @Override
        public void eventReceived() {
            sequences.add(getCurrentSequence().getValue());
        }

        @Override
        public void invalidMessage(UnsupportedDataException e) {
            invalidMessages.add(e);
        }
    }
}
