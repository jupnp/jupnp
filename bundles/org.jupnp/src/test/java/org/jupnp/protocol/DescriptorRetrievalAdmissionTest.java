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
package org.jupnp.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.types.UDN;

class DescriptorRetrievalAdmissionTest {

    @Test
    void descriptorAdmissionLeavesAnAsyncWorkerAvailable() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(5);
        MockUpnpService service = new MockUpnpService(new MockUpnpServiceConfiguration() {
            @Override
            public ExecutorService getAsyncProtocolExecutor() {
                return workers;
            }
        });
        service.startup();
        CountDownLatch started = new CountDownLatch(4);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch deferredDescribed = new CountDownLatch(2);
        AtomicInteger admitted = new AtomicInteger();
        try {
            for (int i = 0; i < 4; i++) {
                workers.submit(new RetrieveRemoteDescriptors(service, descriptor(i)) {
                    @Override
                    protected void describe() {
                        admitted.incrementAndGet();
                        started.countDown();
                        try {
                            release.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                });
            }
            assertTrue(started.await(5, TimeUnit.SECONDS));

            // Six devices have been discovered at once: the two without a slot neither occupy a worker...
            for (int i = 4; i < 6; i++) {
                workers.submit(new RetrieveRemoteDescriptors(service, descriptor(i)) {
                    @Override
                    protected void describe() {
                        admitted.incrementAndGet();
                        deferredDescribed.countDown();
                    }
                }).get(5, TimeUnit.SECONDS);
            }
            assertEquals(4, admitted.get());
            assertTrue(workers.submit(() -> true).get(5, TimeUnit.SECONDS));

            // ...nor are they dropped, they are described as soon as slots become free
            release.countDown();
            assertTrue(deferredDescribed.await(30, TimeUnit.SECONDS));
            assertEquals(6, admitted.get());
        } finally {
            release.countDown();
            workers.shutdownNow();
            try {
                assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
            } finally {
                service.shutdown();
            }
        }
    }

    private static RemoteDevice descriptor(int index) throws Exception {
        return new RemoteDevice(new RemoteDeviceIdentity(new UDN("device-" + index), 1800,
                URI.create("http://127.0.0.1/descriptor-" + index).toURL(), null, null));
    }
}
