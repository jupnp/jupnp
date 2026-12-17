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
package org.jupnp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.jupnp.QueueingThreadPoolExecutor;
import org.jupnp.transport.spi.UpnpStream;

/**
 * A {@link QueueingThreadPoolExecutor} drops the tasks that it can no longer run once it is shut down. An
 * {@link UpnpStream} is an HTTP exchange that somebody waits for, it has to be told that it will not be run.
 */
class QueueingThreadPoolExecutorStreamTest {

    /** Upper bound for events that happen at once unless the test fails. */
    static final long WAIT_SECONDS = 30;

    @Test
    void streamIsRejectedAfterShutdown() {
        QueueingThreadPoolExecutor pool = QueueingThreadPoolExecutor.createInstance("streamIsRejectedAfterShutdown", 1);
        pool.shutdown();
        TestStream stream = new TestStream();

        pool.execute(stream);

        assertInstanceOf(RejectedExecutionException.class, stream.rejection.get());
        assertFalse(stream.started.get());
    }

    @Test
    void streamsAreRejectedWhenShutDownWithQueuedTasks() throws Exception {
        QueueingThreadPoolExecutor pool = QueueingThreadPoolExecutor
                .createInstance("streamsAreRejectedWhenShutDownWithQueuedTasks", 1);
        CountDownLatch threadBusy = new CountDownLatch(1);
        CountDownLatch releaseThread = new CountDownLatch(1);
        TestStream queuedStream = new TestStream();
        TestStream lateStream = new TestStream();
        try {
            // The only thread of the pool is busy, the next task has to wait in the queue
            pool.execute(() -> {
                threadBusy.countDown();
                try {
                    releaseThread.await();
                } catch (InterruptedException e) {
                    // Nothing more to do
                }
            });
            assertTrue(threadBusy.await(WAIT_SECONDS, TimeUnit.SECONDS));
            pool.execute(queuedStream);
            assertEquals(1, pool.getQueue().size());
            assertNull(queuedStream.rejection.get());

            pool.shutdown();

            // A stream that arrives behind queued tasks is rejected at once
            pool.execute(lateStream);
            assertInstanceOf(RejectedExecutionException.class, lateStream.rejection.get());
        } finally {
            releaseThread.countDown();
        }

        // The queued stream is rejected when the pool takes it from the queue and can't run it anymore
        assertTrue(queuedStream.rejected.await(WAIT_SECONDS, TimeUnit.SECONDS), "Queued stream was not rejected");
        assertInstanceOf(RejectedExecutionException.class, queuedStream.rejection.get());
        assertFalse(queuedStream.started.get());
        assertFalse(lateStream.started.get());
    }

    static class TestStream extends UpnpStream {

        final AtomicBoolean started = new AtomicBoolean();
        final AtomicReference<Throwable> rejection = new AtomicReference<>();
        final CountDownLatch rejected = new CountDownLatch(1);

        TestStream() {
            super(null);
        }

        @Override
        public void run() {
            started.set(true);
        }

        @Override
        public void rejected(Throwable failure) {
            rejection.set(failure);
            rejected.countDown();
        }
    }
}
