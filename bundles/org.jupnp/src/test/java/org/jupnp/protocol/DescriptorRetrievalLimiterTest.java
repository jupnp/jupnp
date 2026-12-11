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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.UpnpService;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;

class DescriptorRetrievalLimiterTest {

    private static final String STALLED_HOST = "192.0.2.1";
    private static final String OTHER_HOST = "192.0.2.2";

    @Test
    void retrievalRunsOnTheCallingThreadWhileSlotsAreFree() throws Exception {
        UpnpService service = service(new TestExecutor(Runnable::run));
        AtomicInteger running = new AtomicInteger(-1);
        Thread[] thread = new Thread[1];

        DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "device"), () -> {
            thread[0] = Thread.currentThread();
            running.set(DescriptorRetrievalLimiter.getRunningCount(service));
        });

        assertEquals(Thread.currentThread(), thread[0]);
        assertEquals(1, running.get());
        assertEquals(0, DescriptorRetrievalLimiter.getRunningCount(service));
        assertEquals(0, DescriptorRetrievalLimiter.getPendingCount(service));
    }

    @Test
    void failedRetrievalFreesItsSlot() throws Exception {
        UpnpService service = service(new TestExecutor(Runnable::run));

        assertThrows(IllegalStateException.class,
                () -> DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "device"), () -> {
                    throw new IllegalStateException("Retrieval failed");
                }));

        assertEquals(0, DescriptorRetrievalLimiter.getRunningCount(service));
    }

    @Test
    void retrievalsWithoutSlotAreDeferredUntilSlotsBecomeFree() throws Exception {
        BlockingQueue<Runnable> handedOver = new LinkedBlockingQueue<>();
        UpnpService service = service(new TestExecutor(handedOver::add));
        AtomicInteger described = new AtomicInteger();
        BlockedRetrievals blocked = new BlockedRetrievals(service, STALLED_HOST, described);
        try {
            // Six devices are discovered at once, but there are only four slots
            DescriptorRetrievalLimiter.execute(service, location(STALLED_HOST, "fifth"), described::incrementAndGet);
            DescriptorRetrievalLimiter.execute(service, location(STALLED_HOST, "sixth"), described::incrementAndGet);

            assertEquals(DescriptorRetrievalLimiter.MAX_RUNNING, DescriptorRetrievalLimiter.getRunningCount(service));
            assertEquals(2, DescriptorRetrievalLimiter.getPendingCount(service));
            assertEquals(0, described.get());
            assertTrue(handedOver.isEmpty());

            // Each slot that becomes free is handed over to a pending retrieval
            blocked.release(0);
            assertEquals(1, described.get());
            run(handedOver);
            assertEquals(2, described.get());
            assertEquals(1, DescriptorRetrievalLimiter.getPendingCount(service));
            run(handedOver);
            assertEquals(3, described.get());
            assertEquals(0, DescriptorRetrievalLimiter.getPendingCount(service));
            assertEquals(3, DescriptorRetrievalLimiter.getRunningCount(service));
        } finally {
            blocked.releaseAll();
        }
        assertEquals(6, described.get());
        assertEquals(0, DescriptorRetrievalLimiter.getRunningCount(service));
        assertTrue(handedOver.isEmpty());
    }

    @Test
    void locationThatIsRunningOrPendingIsNotQueuedAgain() throws Exception {
        UpnpService service = service(new TestExecutor(Runnable::run));
        AtomicInteger described = new AtomicInteger();
        AtomicInteger duplicates = new AtomicInteger();
        BlockedRetrievals blocked = new BlockedRetrievals(service, STALLED_HOST, described);
        try {
            DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "device"), described::incrementAndGet);
            assertEquals(1, DescriptorRetrievalLimiter.getPendingCount(service));

            // The same location is pending already
            DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "device"), duplicates::incrementAndGet);
            // The same location is running already
            DescriptorRetrievalLimiter.execute(service, blocked.location(0), duplicates::incrementAndGet);

            assertEquals(1, DescriptorRetrievalLimiter.getPendingCount(service));
            assertEquals(DescriptorRetrievalLimiter.MAX_RUNNING, DescriptorRetrievalLimiter.getRunningCount(service));
        } finally {
            blocked.releaseAll();
        }
        assertEquals(DescriptorRetrievalLimiter.MAX_RUNNING + 1, described.get());
        assertEquals(0, duplicates.get());
        assertEquals(0, DescriptorRetrievalLimiter.getPendingCount(service));

        // It can be retrieved again once it is neither running nor pending
        DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "device"), described::incrementAndGet);
        assertEquals(DescriptorRetrievalLimiter.MAX_RUNNING + 2, described.get());
    }

    @Test
    void hostThatStallsAllSlotsDoesNotHoldUpOtherHosts() throws Exception {
        BlockingQueue<Runnable> handedOver = new LinkedBlockingQueue<>();
        UpnpService service = service(new TestExecutor(handedOver::add));
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        BlockedRetrievals blocked = new BlockedRetrievals(service, STALLED_HOST, new AtomicInteger());
        try {
            // The stalling host has announced more devices before the other host is discovered
            DescriptorRetrievalLimiter.execute(service, location(STALLED_HOST, "fifth"), () -> order.add("fifth"));
            DescriptorRetrievalLimiter.execute(service, location(STALLED_HOST, "sixth"), () -> order.add("sixth"));
            DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "device"), () -> order.add("other"));
            assertEquals(3, DescriptorRetrievalLimiter.getPendingCount(service));

            // The first slot that becomes free is not given to the host that still occupies the other three
            blocked.release(0);
            run(handedOver);
            assertEquals(Collections.singletonList("other"), order);

            // Nobody else is waiting, the stalling host gets its retrievals in the order of their discovery
            run(handedOver);
            run(handedOver);
            assertEquals(Arrays.asList("other", "fifth", "sixth"), order);
            assertEquals(0, DescriptorRetrievalLimiter.getPendingCount(service));
        } finally {
            blocked.releaseAll();
        }
        assertTrue(handedOver.isEmpty());
    }

    @Test
    void pendingRetrievalsAreBounded() throws Exception {
        UpnpService service = service(new TestExecutor(Runnable::run));
        AtomicInteger described = new AtomicInteger();
        AtomicInteger dropped = new AtomicInteger();
        BlockedRetrievals blocked = new BlockedRetrievals(service, STALLED_HOST, described);
        try {
            // A single host cannot use up the queue
            for (int i = 0; i < DescriptorRetrievalLimiter.MAX_PENDING_PER_HOST; i++) {
                DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "device-" + i),
                        described::incrementAndGet);
            }
            assertEquals(DescriptorRetrievalLimiter.MAX_PENDING_PER_HOST,
                    DescriptorRetrievalLimiter.getPendingCount(service));
            DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "one-too-many"), dropped::incrementAndGet);
            assertEquals(DescriptorRetrievalLimiter.MAX_PENDING_PER_HOST,
                    DescriptorRetrievalLimiter.getPendingCount(service));

            // All hosts together cannot exceed the size of the queue either
            for (int host = 0; DescriptorRetrievalLimiter
                    .getPendingCount(service) < DescriptorRetrievalLimiter.MAX_PENDING; host++) {
                for (int i = 0; i < DescriptorRetrievalLimiter.MAX_PENDING_PER_HOST; i++) {
                    DescriptorRetrievalLimiter.execute(service, location("198.51.100." + host, "device-" + i),
                            described::incrementAndGet);
                }
                assertTrue(host < DescriptorRetrievalLimiter.MAX_PENDING, "Pending retrievals are not counted");
            }
            assertEquals(DescriptorRetrievalLimiter.MAX_PENDING, DescriptorRetrievalLimiter.getPendingCount(service));
            DescriptorRetrievalLimiter.execute(service, location("203.0.113.1", "one-too-many"),
                    dropped::incrementAndGet);
            assertEquals(DescriptorRetrievalLimiter.MAX_PENDING, DescriptorRetrievalLimiter.getPendingCount(service));
            assertEquals(DescriptorRetrievalLimiter.MAX_RUNNING, DescriptorRetrievalLimiter.getRunningCount(service));
        } finally {
            blocked.releaseAll();
        }

        // Everything that was queued has been retrieved, only the surplus has been dropped
        assertEquals(DescriptorRetrievalLimiter.MAX_RUNNING + DescriptorRetrievalLimiter.MAX_PENDING, described.get());
        assertEquals(0, dropped.get());
        assertEquals(0, DescriptorRetrievalLimiter.getPendingCount(service));
        assertEquals(0, DescriptorRetrievalLimiter.getRunningCount(service));
    }

    @Test
    void pendingRetrievalsAreDiscardedWhenTheExecutorRejectsThem() throws Exception {
        UpnpService service = service(new TestExecutor(command -> {
            throw new RejectedExecutionException("Rejected");
        }));
        AtomicInteger described = new AtomicInteger();
        AtomicInteger discarded = new AtomicInteger();
        BlockedRetrievals blocked = new BlockedRetrievals(service, STALLED_HOST, described);
        try {
            DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "fifth"), discarded::incrementAndGet);
            DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "sixth"), discarded::incrementAndGet);
            assertEquals(2, DescriptorRetrievalLimiter.getPendingCount(service));

            blocked.release(0);

            assertEquals(0, DescriptorRetrievalLimiter.getPendingCount(service));
            assertEquals(3, DescriptorRetrievalLimiter.getRunningCount(service));
        } finally {
            blocked.releaseAll();
        }
        assertEquals(DescriptorRetrievalLimiter.MAX_RUNNING, described.get());
        assertEquals(0, discarded.get());
        assertEquals(0, DescriptorRetrievalLimiter.getRunningCount(service));

        // The slots are usable again
        DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "fifth"), described::incrementAndGet);
        assertEquals(DescriptorRetrievalLimiter.MAX_RUNNING + 1, described.get());
    }

    @Test
    void pendingRetrievalsAreDiscardedWhenTheExecutorHasBeenShutDown() throws Exception {
        BlockingQueue<Runnable> handedOver = new LinkedBlockingQueue<>();
        TestExecutor executor = new TestExecutor(handedOver::add);
        UpnpService service = service(executor);
        AtomicInteger described = new AtomicInteger();
        AtomicInteger discarded = new AtomicInteger();
        BlockedRetrievals blocked = new BlockedRetrievals(service, STALLED_HOST, described);
        try {
            DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "fifth"), discarded::incrementAndGet);
            assertEquals(1, DescriptorRetrievalLimiter.getPendingCount(service));

            executor.shutdown();
            blocked.release(0);

            assertEquals(0, DescriptorRetrievalLimiter.getPendingCount(service));
        } finally {
            blocked.releaseAll();
        }
        assertEquals(DescriptorRetrievalLimiter.MAX_RUNNING, described.get());
        assertEquals(0, discarded.get());
        assertEquals(0, DescriptorRetrievalLimiter.getRunningCount(service));
        assertTrue(handedOver.isEmpty());
    }

    @Test
    void pendingRetrievalsAreNotLeftBehindWhenTheExecutorLosesThem() throws Exception {
        // Thread pools with a bounded queue discard silently what they cannot take
        UpnpService service = service(new TestExecutor(command -> {
        }));
        AtomicInteger described = new AtomicInteger();
        BlockedRetrievals blocked = new BlockedRetrievals(service, STALLED_HOST, described);
        try {
            DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "fifth"), described::incrementAndGet);
            DescriptorRetrievalLimiter.execute(service, location(OTHER_HOST, "sixth"), described::incrementAndGet);
            assertEquals(2, DescriptorRetrievalLimiter.getPendingCount(service));
        } finally {
            blocked.releaseAll();
        }

        // No slot is lost and the last running retrieval has taken care of the pending ones
        assertEquals(6, described.get());
        assertEquals(0, DescriptorRetrievalLimiter.getPendingCount(service));
        assertEquals(0, DescriptorRetrievalLimiter.getRunningCount(service));
    }

    private static void run(BlockingQueue<Runnable> handedOver) throws InterruptedException {
        Runnable next = handedOver.poll(10, TimeUnit.SECONDS);
        assertNotNull(next, "No pending retrieval has been handed to the executor");
        next.run();
    }

    private static UpnpService service(ExecutorService asyncProtocolExecutor) {
        return new MockUpnpService(new MockUpnpServiceConfiguration() {
            @Override
            public ExecutorService getAsyncProtocolExecutor() {
                return asyncProtocolExecutor;
            }
        });
    }

    private static URL location(String host, String path) throws Exception {
        return URI.create("http://" + host + "/" + path).toURL();
    }

    /**
     * Occupies all slots with retrievals of one host which do not return until they are released.
     */
    private static final class BlockedRetrievals {

        private final List<URL> locations = new ArrayList<>();
        private final List<CountDownLatch> releases = new ArrayList<>();
        private final List<Thread> threads = new ArrayList<>();

        BlockedRetrievals(UpnpService service, String host, AtomicInteger described) throws Exception {
            CountDownLatch started = new CountDownLatch(DescriptorRetrievalLimiter.MAX_RUNNING);
            for (int i = 0; i < DescriptorRetrievalLimiter.MAX_RUNNING; i++) {
                URL location = DescriptorRetrievalLimiterTest.location(host, "blocked-" + i);
                CountDownLatch release = new CountDownLatch(1);
                Thread thread = new Thread(() -> DescriptorRetrievalLimiter.execute(service, location, () -> {
                    started.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    described.incrementAndGet();
                }), "blocked-retrieval-" + i);
                locations.add(location);
                releases.add(release);
                threads.add(thread);
                thread.start();
            }
            assertTrue(started.await(10, TimeUnit.SECONDS));
        }

        URL location(int index) {
            return locations.get(index);
        }

        /**
         * Returns when the retrieval has finished and its thread has done whatever follows from that.
         */
        void release(int index) throws InterruptedException {
            releases.get(index).countDown();
            threads.get(index).join(TimeUnit.SECONDS.toMillis(10));
            assertFalse(threads.get(index).isAlive());
        }

        void releaseAll() throws InterruptedException {
            for (CountDownLatch release : releases) {
                release.countDown();
            }
            for (int i = 0; i < threads.size(); i++) {
                release(i);
            }
        }
    }

    private static final class TestExecutor extends AbstractExecutorService {

        private final Executor executor;
        private volatile boolean shutdown;

        TestExecutor(Executor executor) {
            this.executor = executor;
        }

        @Override
        public void execute(Runnable command) {
            executor.execute(command);
        }

        @Override
        public void shutdown() {
            shutdown = true;
        }

        @Override
        public List<Runnable> shutdownNow() {
            shutdown = true;
            return Collections.emptyList();
        }

        @Override
        public boolean isShutdown() {
            return shutdown;
        }

        @Override
        public boolean isTerminated() {
            return shutdown;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return shutdown;
        }
    }
}
