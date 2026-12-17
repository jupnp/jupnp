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
package org.jupnp.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.transport.impl.StreamClientConfigurationImpl;
import org.jupnp.transport.spi.AbstractStreamClient;
import org.jupnp.transport.spi.StreamClientConfiguration;

/**
 * Tests how {@link AbstractStreamClient} cleans up a request that its caller no longer waits for, or that could not
 * be handed to the request executor.
 */
class AbstractStreamClientCleanupTest {

    /** Upper bound for events that happen at once unless the test fails. */
    static final long WAIT_SECONDS = 30;

    static final StreamRequestMessage REQUEST = new StreamRequestMessage(UpnpRequest.Method.GET,
            URI.create("http://127.0.0.1/description.xml"));
    static final StreamResponseMessage RESPONSE = new StreamResponseMessage(UpnpResponse.Status.OK);

    /** Released at the end of each test so that no request thread stays blocked if an assertion fails. */
    final CountDownLatch testFinished = new CountDownLatch(1);
    final List<ExecutorService> executors = new ArrayList<>();

    @AfterEach
    void releaseThreads() {
        testFinished.countDown();
        for (ExecutorService executor : executors) {
            executor.shutdownNow();
        }
    }

    @Test
    void timeoutInterruptsRunningRequest() throws Exception {
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch requestInterrupted = new CountDownLatch(1);
        // A single request thread. Submitting a request only returns to the sender once the request is running
        ExecutorService executor = register(
                new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()) {
                    @Override
                    public void execute(Runnable command) {
                        super.execute(command);
                        try {
                            if (!requestStarted.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("Request did not start");
                            }
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                });
        TestStreamClient client = new TestStreamClient(new StreamClientConfigurationImpl(executor, 0), () -> {
            requestStarted.countDown();
            try {
                testFinished.await();
            } catch (InterruptedException e) {
                requestInterrupted.countDown();
                throw e;
            }
            return RESPONSE;
        });

        assertNull(client.sendRequest(REQUEST));

        assertTrue(requestInterrupted.await(WAIT_SECONDS, TimeUnit.SECONDS), "Request was not interrupted");
        assertEquals(Collections.singletonList(client.request), client.aborted);
        assertEquals(Collections.singletonList(client.request), client.finished);
        // The only request thread is available again
        assertEquals("next", executor.submit(() -> "next").get(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    @Test
    void timeoutCancelsQueuedRequest() throws Exception {
        ExecutorService executor = register(Executors.newSingleThreadExecutor());
        CountDownLatch threadBusy = new CountDownLatch(1);
        CountDownLatch releaseThread = new CountDownLatch(1);
        executor.execute(() -> {
            threadBusy.countDown();
            try {
                releaseThread.await();
            } catch (InterruptedException e) {
                // The executor is stopped at the end of the test
            }
        });
        assertTrue(threadBusy.await(WAIT_SECONDS, TimeUnit.SECONDS));
        AtomicBoolean requestStarted = new AtomicBoolean();
        TestStreamClient client = new TestStreamClient(new StreamClientConfigurationImpl(executor, 0), () -> {
            requestStarted.set(true);
            return RESPONSE;
        });

        assertNull(client.sendRequest(REQUEST));

        assertEquals(Collections.singletonList(client.request), client.aborted);
        assertEquals(Collections.singletonList(client.request), client.finished);
        // Everything that was queued before this task has been handled when it completes
        releaseThread.countDown();
        executor.submit(() -> "next").get(WAIT_SECONDS, TimeUnit.SECONDS);
        assertFalse(requestStarted.get(), "Request was sent after its sender gave up");
    }

    @Test
    void interruptedSenderInterruptsRunningRequest() throws Exception {
        ExecutorService executor = register(Executors.newSingleThreadExecutor());
        Thread sender = Thread.currentThread();
        CountDownLatch requestInterrupted = new CountDownLatch(1);
        TestStreamClient client = new TestStreamClient(new StreamClientConfigurationImpl(executor, 60), () -> {
            sender.interrupt();
            try {
                testFinished.await();
            } catch (InterruptedException e) {
                requestInterrupted.countDown();
                throw e;
            }
            return RESPONSE;
        });

        try {
            assertThrows(InterruptedException.class, () -> client.sendRequest(REQUEST));
        } finally {
            // Don't leave this thread interrupted for the following tests
            Thread.interrupted();
        }

        assertTrue(requestInterrupted.await(WAIT_SECONDS, TimeUnit.SECONDS), "Request was not interrupted");
        assertEquals(Collections.singletonList(client.request), client.aborted);
        assertEquals(Collections.singletonList(client.request), client.finished);
        // The only request thread is available again
        assertEquals("next", executor.submit(() -> "next").get(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    @Test
    void rejectedRequestIsCleanedUpAndReturnsNoResponse() throws Exception {
        ExecutorService executor = register(Executors.newSingleThreadExecutor());
        executor.shutdown();
        AtomicBoolean requestStarted = new AtomicBoolean();
        TestStreamClient client = new TestStreamClient(new StreamClientConfigurationImpl(executor), () -> {
            requestStarted.set(true);
            return RESPONSE;
        });

        assertNull(client.sendRequest(REQUEST));

        assertEquals(Collections.singletonList(client.request), client.aborted);
        assertEquals(Collections.singletonList(client.request), client.finished);
        assertFalse(requestStarted.get());
    }

    @Test
    void completedRequestReturnsResponseWithoutAbort() throws Exception {
        ExecutorService executor = register(Executors.newSingleThreadExecutor());
        TestStreamClient client = new TestStreamClient(new StreamClientConfigurationImpl(executor), () -> RESPONSE);

        assertSame(RESPONSE, client.sendRequest(REQUEST));

        assertEquals(Collections.emptyList(), client.aborted);
        assertEquals(Collections.singletonList(client.request), client.finished);
    }

    private ExecutorService register(ExecutorService executor) {
        executors.add(executor);
        return executor;
    }

    static class TestStreamClient extends AbstractStreamClient<StreamClientConfiguration, Object> {

        final StreamClientConfiguration configuration;
        final Callable<StreamResponseMessage> callable;
        final Object request = new Object();
        final List<Object> aborted = Collections.synchronizedList(new ArrayList<>());
        final List<Object> finished = Collections.synchronizedList(new ArrayList<>());

        TestStreamClient(StreamClientConfiguration configuration, Callable<StreamResponseMessage> callable) {
            this.configuration = configuration;
            this.callable = callable;
        }

        @Override
        public StreamClientConfiguration getConfiguration() {
            return configuration;
        }

        @Override
        protected Object createRequest(StreamRequestMessage requestMessage) {
            return request;
        }

        @Override
        protected Callable<StreamResponseMessage> createCallable(StreamRequestMessage requestMessage, Object request) {
            return callable;
        }

        @Override
        protected void abort(Object request) {
            aborted.add(request);
        }

        @Override
        protected boolean logExecutionException(Throwable t) {
            return false;
        }

        @Override
        protected void onFinally(Object request) {
            finished.add(request);
        }

        @Override
        public void stop() {
        }
    }
}
