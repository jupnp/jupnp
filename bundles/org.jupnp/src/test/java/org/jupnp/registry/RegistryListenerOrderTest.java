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
package org.jupnp.registry;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.data.SampleDeviceRoot;
import org.jupnp.data.SampleServiceOne;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.RemoteGENASubscription;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.gena.IncomingEventRequestMessage;
import org.jupnp.model.message.gena.OutgoingEventRequestMessage;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.state.StateVariableValue;
import org.jupnp.model.types.UDN;
import org.jupnp.model.types.UnsignedIntegerFourBytes;

/**
 * A listener is told about the changes of a device in the order in which the registry made them, although the
 * notifications are executed by a thread pool.
 */
class RegistryListenerOrderTest {

    @Test
    void globalBacklogReconcilesTheFinalAdditionAndRemoval() throws Exception {
        List<RemoteDevice> registered = new ArrayList<>();
        List<RemoteDevice> visible = new ArrayList<>();
        ListenerNotifications<RemoteDevice> pending = new ListenerNotifications<>(candidate -> true,
                () -> List.copyOf(registered), (listener, device) -> visible.add(device), (listener, device) -> {
                }, (listener, device) -> visible.remove(device));
        RegistryListener listener = new DefaultRegistryListener();
        RemoteDevice original = SampleData.createRemoteDevice();
        registered.add(original);
        pending.added(Runnable::run, listener, original, null);
        assertEquals(List.of(original), visible);

        List<Runnable> scheduled = new ArrayList<>();
        Executor paused = scheduled::add;
        for (int i = 0; i < ListenerNotifications.MAX_TOTAL_PENDING; i++) {
            RemoteDevice transientDevice = new RemoteDevice(
                    new RemoteDeviceIdentity(new UDN("device-" + i), original.getIdentity()));
            pending.added(paused, listener, transientDevice, null);
        }
        registered.remove(original);
        pending.removed(paused, listener, original);
        RemoteDevice remaining = new RemoteDevice(
                new RemoteDeviceIdentity(new UDN("remaining"), original.getIdentity()));
        registered.add(remaining);
        pending.added(paused, listener, remaining, null);

        scheduled.get(0).run();

        assertEquals(List.of(remaining), visible);
    }

    @Test
    void globalBacklogReconcilesTheListenerHoldingIt() throws Exception {
        RemoteDevice device = SampleData.createRemoteDevice();
        RegistryListener behind = new DefaultRegistryListener();
        RegistryListener current = new DefaultRegistryListener();
        List<String> behindNotifications = new ArrayList<>();
        List<String> currentNotifications = new ArrayList<>();
        ListenerNotifications<RemoteDevice> pending = new ListenerNotifications<>(candidate -> true,
                () -> List.of(device),
                (listener, added) -> (listener == behind ? behindNotifications : currentNotifications)
                        .add("added " + added.getIdentity().getUdn().getIdentifierString()),
                (listener, updated) -> (listener == behind ? behindNotifications : currentNotifications)
                        .add("updated " + updated.getIdentity().getUdn().getIdentifierString()),
                (listener, removed) -> (listener == behind ? behindNotifications : currentNotifications)
                        .add("removed " + removed.getIdentity().getUdn().getIdentifierString()));
        pending.added(Runnable::run, current, device, null);

        List<Runnable> scheduled = new ArrayList<>();
        Executor paused = scheduled::add;
        for (int i = 0; i < ListenerNotifications.MAX_TOTAL_PENDING; i++) {
            pending.added(paused, behind,
                    new RemoteDevice(new RemoteDeviceIdentity(new UDN("device-" + i), device.getIdentity())), null);
        }
        pending.updated(paused, current, device);

        scheduled.get(0).run();

        // The listener that is up to date gets its notification, the other one only the registered device
        String udn = device.getIdentity().getUdn().getIdentifierString();
        assertEquals(List.of("added " + udn, "updated " + udn), currentNotifications);
        assertEquals(List.of("added " + udn), behindNotifications);
    }

    @Test
    void notificationForRemovedListenerIsDropped() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        try {
            RegistryImpl registry = (RegistryImpl) upnpService.getRegistry();
            SlowListener listener = new SlowListener();
            listener.finishFirst.countDown();
            registry.addListener(listener);
            RemoteDevice device = SampleData.createRemoteDevice();
            registry.addDevice(device);
            assertEquals(List.of("added 127.0.0.1"), listener.notifications);
            registry.removeListener(listener);

            // A registry change that had looked up the listeners to notify before this one was removed
            List<Runnable> scheduled = new ArrayList<>();
            registry.remoteListenerNotifications.removed(scheduled::add, listener, device);

            assertEquals(List.of(), scheduled);
            assertEquals(List.of("added 127.0.0.1"), listener.notifications);
        } finally {
            upnpService.shutdown();
        }
    }

    /**
     * Records what it is told. The first notification does not return before {@link #finishFirst} is counted down.
     */
    static class SlowListener extends DefaultRegistryListener {

        final List<String> notifications = new CopyOnWriteArrayList<>();
        final CountDownLatch firstStarted = new CountDownLatch(1);
        final CountDownLatch finishFirst = new CountDownLatch(1);
        final Semaphore delivered = new Semaphore(0);
        private final AtomicBoolean started = new AtomicBoolean();

        @Override
        public void remoteDeviceAdded(Registry registry, RemoteDevice device) {
            notified("added", device);
        }

        @Override
        public void remoteDeviceUpdated(Registry registry, RemoteDevice device) {
            notified("updated", device);
        }

        @Override
        public void remoteDeviceRemoved(Registry registry, RemoteDevice device) {
            notified("removed", device);
        }

        private void notified(String change, RemoteDevice device) {
            if (started.compareAndSet(false, true)) {
                firstStarted.countDown();
                try {
                    finishFirst.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            notifications.add(change + " " + device.getIdentity().getDescriptorURL().getHost());
            delivered.release();
        }
    }

    @Test
    void removalIsDeliveredAfterAddition() throws Exception {
        MockUpnpService upnpService = new MockUpnpService(false, false, true);
        upnpService.startup();

        SlowListener listener = new SlowListener();
        upnpService.getRegistry().addListener(listener);

        RemoteDevice device = SampleData.createRemoteDevice();
        upnpService.getRegistry().addDevice(device);
        assertTrue(listener.firstStarted.await(10, TimeUnit.SECONDS));
        assertTrue(upnpService.getRegistry().removeDevice(device));

        assertFalse(listener.delivered.tryAcquire(500, TimeUnit.MILLISECONDS));
        listener.finishFirst.countDown();
        assertTrue(listener.delivered.tryAcquire(2, 10, TimeUnit.SECONDS));
        assertEquals(List.of("added 127.0.0.1", "removed 127.0.0.1"), listener.notifications);

        upnpService.shutdown();
    }

    @Test
    void additionOfReplacementIsDeliveredAfterRemoval() throws Exception {
        MockUpnpService upnpService = new MockUpnpService(false, false, true);
        upnpService.startup();

        upnpService.getRegistry().addDevice(SampleData.createRemoteDevice());
        SlowListener listener = new SlowListener();
        upnpService.getRegistry().addListener(listener);

        // Same UDN at another address, the registry removes the registered device and adds this one
        upnpService.getRegistry()
                .addDevice(SampleData.createRemoteDevice(SampleData.createSecondRemoteDeviceIdentity(1800)));
        assertTrue(listener.firstStarted.await(10, TimeUnit.SECONDS));

        assertFalse(listener.delivered.tryAcquire(500, TimeUnit.MILLISECONDS));
        listener.finishFirst.countDown();
        assertTrue(listener.delivered.tryAcquire(2, 10, TimeUnit.SECONDS));
        assertEquals(List.of("removed 127.0.0.1", "added 127.0.0.2"), listener.notifications);

        upnpService.shutdown();
    }

    @Test
    void slowListenerDelaysNeitherOtherListenersNorOtherDevices() throws Exception {
        MockUpnpService upnpService = new MockUpnpService(false, false, true);
        upnpService.startup();

        SlowListener slowListener = new SlowListener();
        upnpService.getRegistry().addListener(slowListener);
        final CountDownLatch otherListenerDone = new CountDownLatch(2);
        upnpService.getRegistry().addListener(new DefaultRegistryListener() {
            @Override
            public void remoteDeviceAdded(Registry registry, RemoteDevice device) {
                otherListenerDone.countDown();
            }

            @Override
            public void remoteDeviceRemoved(Registry registry, RemoteDevice device) {
                otherListenerDone.countDown();
            }
        });

        RemoteDevice device = SampleData.createRemoteDevice();
        upnpService.getRegistry().addDevice(device);
        assertTrue(slowListener.firstStarted.await(10, TimeUnit.SECONDS));
        assertTrue(upnpService.getRegistry().removeDevice(device));
        assertTrue(otherListenerDone.await(10, TimeUnit.SECONDS));

        upnpService.getRegistry().addDevice(new RemoteDevice(new RemoteDeviceIdentity(new UDN("another-device"),
                SampleData.createSecondRemoteDeviceIdentity(1800))));
        assertTrue(slowListener.delivered.tryAcquire(10, TimeUnit.SECONDS));
        assertEquals(List.of("added 127.0.0.2"), slowListener.notifications);

        slowListener.finishFirst.countDown();
        assertTrue(slowListener.delivered.tryAcquire(2, 10, TimeUnit.SECONDS));

        upnpService.shutdown();
    }

    @Test
    void pendingUpdatesOfSlowListenerAreNotRepeated() throws Exception {
        MockUpnpService upnpService = new MockUpnpService(false, false, true);
        upnpService.startup();

        SlowListener listener = new SlowListener();
        upnpService.getRegistry().addListener(listener);

        RemoteDevice device = SampleData.createRemoteDevice();
        upnpService.getRegistry().addDevice(device);
        assertTrue(listener.firstStarted.await(10, TimeUnit.SECONDS));
        for (int i = 0; i < 2 * ListenerNotifications.MAX_PENDING; i++) {
            assertTrue(upnpService.getRegistry().update(device.getIdentity()));
        }
        assertTrue(upnpService.getRegistry().removeDevice(device));

        listener.finishFirst.countDown();
        assertTrue(listener.delivered.tryAcquire(3, 10, TimeUnit.SECONDS));
        assertEquals(List.of("added 127.0.0.1", "updated 127.0.0.1", "removed 127.0.0.1"), listener.notifications);

        upnpService.shutdown();
    }

    @Test
    void saturatedDeviceQueueReconcilesToTheFinalRemoval() throws Exception {
        MockUpnpService upnpService = new MockUpnpService(false, false, true);
        upnpService.startup();

        SlowListener listener = new SlowListener();
        upnpService.getRegistry().addListener(listener);

        RemoteDevice device = SampleData.createRemoteDevice();
        upnpService.getRegistry().addDevice(device);
        assertTrue(listener.firstStarted.await(10, TimeUnit.SECONDS));
        for (int i = 0; i < ListenerNotifications.MAX_PENDING; i++) {
            assertTrue(upnpService.getRegistry().removeDevice(device));
            upnpService.getRegistry().addDevice(device);
        }

        assertTrue(upnpService.getRegistry().removeDevice(device));
        listener.finishFirst.countDown();
        assertTrue(listener.delivered.tryAcquire(2, 10, TimeUnit.SECONDS));
        assertFalse(listener.delivered.tryAcquire(500, TimeUnit.MILLISECONDS));
        assertEquals(List.of("added 127.0.0.1", "removed 127.0.0.1"), listener.notifications);
        assertNull(upnpService.getRegistry().getRemoteDevice(device.getIdentity().getUdn(), true));

        upnpService.shutdown();
    }

    @Test
    void hydrationKeepsPendingSubscriptionForAnUnchangedService() {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();
        RemoteDevice partial = SampleData.createRemoteDevice();
        partial.setDescriptorRetry(new RemoteDevice.DescriptorRetry(0, 0, 1));
        registry.addDevice(partial);
        RemoteGENASubscription pending = new RemoteGENASubscription(SampleData.getFirstService(partial), 1800) {
            @Override
            public void established() {
            }

            @Override
            public void eventReceived() {
            }

            @Override
            public void invalidMessage(UnsupportedDataException e) {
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
        };
        pending.setSubscriptionId("pending");
        try {
            RemoteDevice hydrated = SampleData.createRemoteDevice();
            registry.addDevice(hydrated);
            assertSame(hydrated, registry.getRemoteDevice(hydrated.getIdentity().getUdn(), true));
            assertTrue(registry.addRemoteSubscriptionIfDevicePresent(pending));
            registry.removeDevice(hydrated);

            registry.addDevice(SampleData.createRemoteDevice());
            assertFalse(registry.addRemoteSubscriptionIfDevicePresent(pending));
        } finally {
            upnpService.shutdown();
        }
    }

    /** A subscription with an identifier, as if established, that records how it ended and how often it was told. */
    static class RecordingSubscription extends RemoteGENASubscription {

        final List<CancelReason> ended = new ArrayList<>();
        int events;

        RecordingSubscription(RemoteService service, String subscriptionId) {
            super(service, 1800);
            setSubscriptionId(subscriptionId);
        }

        @Override
        public void established() {
        }

        @Override
        public void eventReceived() {
            events++;
        }

        @Override
        public void invalidMessage(UnsupportedDataException e) {
        }

        @Override
        public void failed(UpnpResponse responseStatus) {
        }

        @Override
        public void ended(CancelReason reason, UpnpResponse responseStatus) {
            ended.add(reason);
        }

        @Override
        public void eventsMissed(int numberOfMissedEvents) {
        }
    }

    private static RemoteDevice createPartiallyDescribedRemoteDevice() {
        RemoteDevice partial = SampleData.createRemoteDevice();
        partial.setDescriptorRetry(new RemoteDevice.DescriptorRetry(0, 0, 1));
        return partial;
    }

    @Test
    void hydrationKeepsEstablishedSubscriptionForAnUnchangedServiceAndItsEvents() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();
        try {
            RemoteDevice partial = createPartiallyDescribedRemoteDevice();
            registry.addDevice(partial);
            RecordingSubscription subscription = new RecordingSubscription(SampleData.getFirstService(partial),
                    "uuid:kept");
            registry.addRemoteSubscription(subscription);

            RemoteDevice hydrated = SampleData.createRemoteDevice();
            registry.addDevice(hydrated);
            assertSame(hydrated, registry.getRemoteDevice(hydrated.getIdentity().getUdn(), true));
            assertSame(subscription, registry.getRemoteSubscription("uuid:kept"));
            assertEquals(List.of(), subscription.ended);

            // An event of the device reaches the subscription through the callback resource of the new graph
            RemoteService hydratedService = SampleData.getFirstService(hydrated);
            assertEquals(hydrated.normalizeURI(hydratedService.getEventSubscriptionURI()),
                    subscription.getEventSubscriptionURL());
            List<StateVariableValue> values = new ArrayList<>();
            values.add(new StateVariableValue(hydratedService.getStateVariable("Status"), false));
            values.add(new StateVariableValue(hydratedService.getStateVariable("Target"), true));
            OutgoingEventRequestMessage event = new OutgoingEventRequestMessage(subscription,
                    URI.create("http://10.0.0.123/this/is/ignored/anyway").toURL(), new UnsignedIntegerFourBytes(0),
                    values);
            event.getOperation()
                    .setUri(upnpService.getConfiguration().getNamespace().getEventCallbackPath(hydratedService));
            upnpService.getConfiguration().getGenaEventProcessor().writeBody(event);
            upnpService.getProtocolFactory()
                    .createReceivingSync(new IncomingEventRequestMessage(event, hydratedService)).run();
            assertEquals(1, subscription.events);
            assertEquals("0", subscription.getCurrentValues().get("Status").toString());
            assertEquals("1", subscription.getCurrentValues().get("Target").toString());

            // It still ends with the device
            assertTrue(registry.removeDevice(hydrated));
            assertNull(registry.getRemoteSubscription("uuid:kept"));
            assertEquals(List.of(CancelReason.DEVICE_WAS_REMOVED), subscription.ended);
        } finally {
            upnpService.shutdown();
        }
    }

    @Test
    void hydrationEndsSubscriptionWhoseServiceDisappeared() {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();
        try {
            RemoteDevice partial = createPartiallyDescribedRemoteDevice();
            registry.addDevice(partial);
            RecordingSubscription unchanged = new RecordingSubscription(SampleData.getFirstService(partial),
                    "uuid:unchanged");
            registry.addRemoteSubscription(unchanged);
            RecordingSubscription disappeared = new RecordingSubscription(
                    partial.getEmbeddedDevices()[0].getServices()[0], "uuid:disappeared");
            registry.addRemoteSubscription(disappeared);

            // The same root device and service, but the embedded devices are no longer described
            RemoteDevice replacement = new SampleDeviceRoot(SampleData.createRemoteDeviceIdentity(),
                    new SampleServiceOne().newInstanceRemote(SampleData.getRemoteServiceConstructor()), null)
                    .newInstance(SampleData.getRemoteDeviceConstructor());
            registry.addDevice(replacement);
            assertSame(replacement, registry.getRemoteDevice(replacement.getIdentity().getUdn(), true));

            assertNull(registry.getRemoteSubscription("uuid:disappeared"));
            assertEquals(List.of(CancelReason.DEVICE_WAS_REMOVED), disappeared.ended);
            assertSame(unchanged, registry.getRemoteSubscription("uuid:unchanged"));
            assertEquals(List.of(), unchanged.ended);
        } finally {
            upnpService.shutdown();
        }
    }

    @Test
    void hydrationEndsSubscriptionWhoseEventSubscriptionUrlChanged() {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();
        try {
            RemoteDevice partial = createPartiallyDescribedRemoteDevice();
            registry.addDevice(partial);
            RecordingSubscription subscription = new RecordingSubscription(SampleData.getFirstService(partial),
                    "uuid:moved");
            registry.addRemoteSubscription(subscription);

            RemoteService moved = new SampleServiceOne() {
                @Override
                public URI getEventSubscriptionURI() {
                    return URI.create("service/upnp-org/MY-SERVICE-123/moved");
                }
            }.newInstanceRemote(SampleData.getRemoteServiceConstructor());
            RemoteDevice replacement = new SampleDeviceRoot(SampleData.createRemoteDeviceIdentity(), moved, null)
                    .newInstance(SampleData.getRemoteDeviceConstructor());
            registry.addDevice(replacement);
            assertSame(replacement, registry.getRemoteDevice(replacement.getIdentity().getUdn(), true));

            assertNull(registry.getRemoteSubscription("uuid:moved"));
            assertEquals(List.of(CancelReason.DEVICE_WAS_REMOVED), subscription.ended);

            // Nothing is left that would be renewed at the previous URL or ended a second time
            assertTrue(registry.removeDevice(replacement));
            assertEquals(List.of(CancelReason.DEVICE_WAS_REMOVED), subscription.ended);
        } finally {
            upnpService.shutdown();
        }
    }
}
