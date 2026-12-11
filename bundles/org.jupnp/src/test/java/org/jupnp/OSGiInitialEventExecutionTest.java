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
package org.jupnp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

class OSGiInitialEventExecutionTest {

    @Test
    void initialEventIsExecutedByEventDeliveryExecutor() throws Exception {
        OSGiUpnpServiceConfiguration configuration = new OSGiUpnpServiceConfiguration();
        configuration.createExecutorServices();
        try {
            CountDownLatch notified = new CountDownLatch(1);
            AtomicReference<String> thread = new AtomicReference<>();

            configuration.executeInitialEvent(() -> {
                thread.set(Thread.currentThread().getName());
                notified.countDown();
            });

            assertTrue(notified.await(30, TimeUnit.SECONDS));
            // Like all other events of the subscription
            assertTrue(thread.get().startsWith("upnp-event-"), thread.get());
        } finally {
            configuration.shutdownExecutorServices();
        }
    }

    @Test
    void initialEventIsRejectedWhenAsyncProtocolQueueIsFull() throws Exception {
        // A configuration which sends events with the async protocol executor, whose bounded queue discards silently
        OSGiUpnpServiceConfiguration configuration = new OSGiUpnpServiceConfiguration() {
            @Override
            public ExecutorService getEventDeliveryExecutor() {
                return getAsyncProtocolExecutor();
            }
        };
        configuration.createExecutorServices();
        ExecutorService executor = configuration.getAsyncProtocolExecutor();
        BlockingQueue<Runnable> queue = ((ThreadPoolExecutor) executor).getQueue();
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger notified = new AtomicInteger();
        try {
            // All threads are busy
            CountDownLatch started = new CountDownLatch(configuration.asyncThreadPoolSize);
            for (int i = 0; i < configuration.asyncThreadPoolSize; i++) {
                executor.execute(() -> {
                    started.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            assertTrue(started.await(30, TimeUnit.SECONDS));

            // The last place in the queue is taken by an initial event
            assertTrue(queue.remainingCapacity() < Integer.MAX_VALUE, "The queue is not bounded");
            while (queue.remainingCapacity() > 1) {
                executor.execute(() -> {
                });
            }
            configuration.executeInitialEvent(notified::incrementAndGet);
            assertEquals(0, queue.remainingCapacity());

            // The subscription has to be told that it is not going to get its initial event
            assertThrows(RejectedExecutionException.class,
                    () -> configuration.executeInitialEvent(notified::incrementAndGet));
            assertEquals(0, notified.get());
        } finally {
            release.countDown();
            configuration.shutdownExecutorServices();
        }
    }
}
