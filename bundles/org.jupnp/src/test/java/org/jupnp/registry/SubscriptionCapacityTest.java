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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.LocalGENASubscription;
import org.jupnp.model.gena.RemoteGENASubscription;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;

class SubscriptionCapacityTest {

    @Test
    void concurrentAdmissionsShareTheSameCapacityLimit() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();
        LocalDevice device = SampleData.createLocalDevice();
        registry.addDevice(device);
        LocalService service = SampleData.getFirstService(device);
        LocalGENASubscription first = newLocalSubscription(service, "first");
        LocalGENASubscription second = newLocalSubscription(service, "second");
        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> firstResult = workers.submit(() -> {
                start.await();
                return registry.addLocalSubscriptionIfCapacity(first, 1);
            });
            Future<Boolean> secondResult = workers.submit(() -> {
                start.await();
                return registry.addLocalSubscriptionIfCapacity(second, 1);
            });
            boolean firstAdmitted = firstResult.get(5, TimeUnit.SECONDS);
            assertNotEquals(firstAdmitted, secondResult.get(5, TimeUnit.SECONDS));
            LocalGENASubscription registered = firstAdmitted ? first : second;
            LocalGENASubscription pending = firstAdmitted ? second : first;
            assertSame(registered, registry.getLocalSubscription(registered.getSubscriptionId()));
            assertTrue(registry.removeLocalSubscription(registered));
            assertTrue(registry.addLocalSubscriptionIfCapacity(pending, 1));
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void subscriptionIsOnlyAddedWhileItsDeviceIsRegistered() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();
        LocalDevice device = SampleData.createLocalDevice();
        LocalGENASubscription subscription = newLocalSubscription(SampleData.getFirstService(device), "subscription");
        assertFalse(registry.addLocalSubscriptionIfCapacity(subscription, 1));

        registry.addDevice(device);
        assertTrue(registry.addLocalSubscriptionIfCapacity(subscription, 1));
        registry.removeDevice(device);
        assertNull(registry.getLocalSubscription(subscription.getSubscriptionId()));
        assertFalse(registry.addLocalSubscriptionIfCapacity(subscription, 1));

        // Another device with the same UDN has other services
        registry.addDevice(SampleData.createLocalDevice());
        assertFalse(registry.addLocalSubscriptionIfCapacity(subscription, 1));
    }

    @Test
    void deferredExpirationLeavesTheRenewedRegistryItemInPlace() {
        RegistryImpl registry = new RegistryImpl();
        RemoteGENASubscription subscription = new RemoteGENASubscription(
                SampleData.getFirstService(SampleData.createRemoteDevice()), 60) {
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
        subscription.setSubscriptionId("subscription");
        registry.addRemoteSubscription(subscription);
        RegistryItem<String, RemoteGENASubscription> original = registry.remoteItems.getSubscriptionItems().iterator()
                .next();

        subscription.setActualSubscriptionDurationSeconds(120);
        registry.updateRemoteSubscription(subscription);

        assertFalse(registry.removeRemoteSubscriptionIfCurrent(original));
        assertSame(subscription, registry.getRemoteSubscription(subscription.getSubscriptionId()));
        assertTrue(registry
                .removeRemoteSubscriptionIfCurrent(registry.remoteItems.getSubscriptionItems().iterator().next()));
    }

    private static LocalGENASubscription newLocalSubscription(LocalService service, String id) throws Exception {
        LocalGENASubscription subscription = new LocalGENASubscription(service, List.of()) {
            @Override
            public void established() {
            }

            @Override
            public void ended(CancelReason reason) {
            }

            @Override
            public void eventReceived() {
            }
        };
        subscription.setSubscriptionId(id);
        return subscription;
    }
}
