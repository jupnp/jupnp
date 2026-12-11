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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.net.URI;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.transport.impl.StreamClientConfigurationImpl;
import org.jupnp.transport.spi.AbstractStreamClient;

/**
 * Tests the bookkeeping of failed requests in {@link AbstractStreamClient}.
 */
class AbstractStreamClientTest {

    private static final int FAILED_REQUESTS_MAX_SIZE = 100;
    private static final int URI_MAX_LENGTH = 8000;

    private final ExecutorService executorService = Executors.newSingleThreadExecutor();
    private final TestStreamClient client = new TestStreamClient(
            new StreamClientConfigurationImpl(executorService, 10, 5, 600, 1));

    @AfterEach
    void tearDown() {
        executorService.shutdownNow();
    }

    @Test
    void successfulRequestsAreNotRemembered() throws Exception {
        for (int i = 0; i < 2 * FAILED_REQUESTS_MAX_SIZE; i++) {
            assertNotNull(client.sendRequest(request("http://127.0.0.1/ok/" + i)));
        }

        assertEquals(2 * FAILED_REQUESTS_MAX_SIZE, client.requests);
        assertEquals(0, bookkeeping("failedRequests").size());
    }

    @Test
    void failedRequestIsRetriedUntilRetryIterationsAreReached() throws Exception {
        TestStreamClient retryingClient = new TestStreamClient(
                new StreamClientConfigurationImpl(executorService, 10, 5, 600, 3));

        for (int i = 0; i < 5; i++) {
            assertNull(retryingClient.sendRequest(request("http://127.0.0.1/fail/retry")));
        }

        assertEquals(3, retryingClient.requests);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void onlyStartedRequestsCountAsFailuresWhenTheCallerTimesOut(boolean startRequest) throws Exception {
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch finishRequest = new CountDownLatch(1);
        ExecutorService timeoutExecutor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>()) {
            @Override
            protected <T> RunnableFuture<T> newTaskFor(Callable<T> callable) {
                return new FutureTask<>(callable) {
                    @Override
                    public T get(long timeout, TimeUnit unit) throws InterruptedException, TimeoutException {
                        if (startRequest) {
                            assertTrue(requestStarted.await(5, TimeUnit.SECONDS));
                        }
                        throw new TimeoutException();
                    }
                };
            }

            @Override
            public void execute(Runnable task) {
                if (startRequest) {
                    super.execute(task);
                }
            }
        };
        TestStreamClient retryingClient = new TestStreamClient(
                new StreamClientConfigurationImpl(timeoutExecutor, 60, 5, 600, 1)) {
            @Override
            protected Callable<StreamResponseMessage> createCallable(StreamRequestMessage message, URI request) {
                return () -> {
                    requestStarted.countDown();
                    finishRequest.await();
                    return new StreamResponseMessage(UpnpResponse.Status.OK);
                };
            }
        };

        try {
            StreamRequestMessage request = request("http://127.0.0.1/descriptor.xml");
            assertNull(retryingClient.sendRequest(request));
            assertNull(retryingClient.sendRequest(request));
            assertEquals(startRequest ? 1 : 2, retryingClient.requests);
        } finally {
            finishRequest.countDown();
            timeoutExecutor.shutdownNow();
        }
    }

    @Test
    void overlongUriIsIgnored() throws Exception {
        String prefix = "http://127.0.0.1/ok/";

        assertNull(client.sendRequest(request(prefix + "a".repeat(URI_MAX_LENGTH - prefix.length() + 1))));

        assertEquals(0, client.requests);
        assertEquals(0, bookkeeping("failedRequests").size());

        assertNotNull(client.sendRequest(request(prefix + "a".repeat(URI_MAX_LENGTH - prefix.length()))));
        assertEquals(1, client.requests);
    }

    private static StreamRequestMessage request(String uri) {
        return new StreamRequestMessage(UpnpRequest.Method.GET, URI.create(uri));
    }

    private Map<?, ?> bookkeeping(String name) throws ReflectiveOperationException {
        Field field = AbstractStreamClient.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<?, ?>) field.get(client);
    }

    private static class TestStreamClient extends AbstractStreamClient<StreamClientConfigurationImpl, URI> {

        private final StreamClientConfigurationImpl configuration;
        int requests;

        TestStreamClient(StreamClientConfigurationImpl configuration) {
            this.configuration = configuration;
        }

        @Override
        protected URI createRequest(StreamRequestMessage requestMessage) {
            requests++;
            return requestMessage.getUri();
        }

        @Override
        protected Callable<StreamResponseMessage> createCallable(StreamRequestMessage requestMessage, URI request) {
            return () -> {
                if (request.getPath().startsWith("/fail/")) {
                    throw new IllegalStateException("Request failed");
                }
                return new StreamResponseMessage(UpnpResponse.Status.OK);
            };
        }

        @Override
        protected void abort(URI request) {
            // Nothing to abort
        }

        @Override
        protected boolean logExecutionException(Throwable t) {
            return true;
        }

        @Override
        public void stop() {
            // Nothing to stop
        }

        @Override
        public StreamClientConfigurationImpl getConfiguration() {
            return configuration;
        }
    }
}
