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

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.controlpoint.ControlPoint;
import org.jupnp.controlpoint.SubscriptionCallback;
import org.jupnp.data.SampleData;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.GENASubscription;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;

/**
 * A local subscription delivers its events with its own monitor held, on the thread that changed the state of the
 * service. Ending the subscription through its callback at the same time must not wait for that thread while keeping
 * it from delivering the event.
 */
class LocalSubscriptionCallbackEndTest {

    @Test
    void endWhileEventIsDelivered() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice device = GenaSampleData.createTestDevice(GenaSampleData.LocalTestService.class);
        upnpService.getRegistry().addDevice(device);
        LocalService<?> localService = SampleData.getFirstService(device);

        CountDownLatch eventsReceived = new CountDownLatch(2); // The initial event and the state change
        AtomicInteger ended = new AtomicInteger();
        Thread[] threads = new Thread[2]; // The thread calling end() and the thread changing the state

        SubscriptionCallback callback = new SubscriptionCallback(localService) {

            @Override
            public ControlPoint getControlPoint() {
                // Used by end() on its way to the subscription: this is when the state of the service changes
                if (Thread.currentThread() == threads[0] && threads[1] == null) {
                    threads[1] = new Thread(() -> localService.getManager().getPropertyChangeSupport()
                            .firePropertyChange("Status", false, true));
                    threads[1].setDaemon(true);
                    threads[1].start();
                    try {
                        eventsReceived.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return super.getControlPoint();
            }

            @Override
            protected void failed(GENASubscription subscription, UpnpResponse responseStatus, Exception exception,
                    String defaultMsg) {
                fail(defaultMsg);
            }

            @Override
            protected void established(GENASubscription subscription) {
            }

            @Override
            protected void ended(GENASubscription subscription, CancelReason reason, UpnpResponse responseStatus) {
                ended.incrementAndGet();
            }

            @Override
            protected void eventReceived(GENASubscription subscription) {
                eventsReceived.countDown();
            }

            @Override
            protected void eventsMissed(GENASubscription subscription, int numberOfMissedEvents) {
            }
        };

        upnpService.getControlPoint().execute(callback);
        assertEquals(1, eventsReceived.getCount());
        String subscriptionId = callback.getSubscription().getSubscriptionId();
        assertNotNull(upnpService.getRegistry().getLocalSubscription(subscriptionId));

        threads[0] = new Thread(callback::end);
        threads[0].setDaemon(true);
        threads[0].start();

        threads[0].join(10000);
        assertNotNull(threads[1]);
        threads[1].join(10000);
        for (Thread thread : threads) {
            assertFalse(thread.isAlive(), "Deadlock of SubscriptionCallback#end() and the delivery of an event");
        }

        assertEquals(0, eventsReceived.getCount());
        assertEquals(1, ended.get());
        assertNull(callback.getSubscription());
        assertNull(upnpService.getRegistry().getLocalSubscription(subscriptionId));

        // Already ended
        callback.end();
        assertEquals(1, ended.get());

        upnpService.shutdown();
    }
}
