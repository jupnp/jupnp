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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.jupnp.DefaultUpnpServiceConfiguration;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.transport.TransportConfiguration;
import org.jupnp.transport.spi.AbstractStreamClient;
import org.jupnp.transport.spi.StreamClient;
import org.jupnp.transport.spi.StreamClientConfiguration;
import org.jupnp.transport.spi.StreamServer;
import org.jupnp.transport.spi.StreamServerConfiguration;

/**
 * Tests the executors that {@link DefaultUpnpServiceConfiguration} gives to its {@link StreamClient}s and to the
 * delivery of GENA events.
 */
class DefaultUpnpServiceConfigurationTest {

    /** Upper bound for events that happen at once unless the test fails. */
    static final long WAIT_SECONDS = 30;

    static final StreamRequestMessage REQUEST = new StreamRequestMessage(UpnpRequest.Method.GET,
            URI.create("http://127.0.0.1/description.xml"));
    static final StreamResponseMessage RESPONSE = new StreamResponseMessage(UpnpResponse.Status.OK);

    final DefaultUpnpServiceConfiguration configuration = new DefaultUpnpServiceConfiguration() {
        @Override
        @SuppressWarnings("rawtypes")
        protected TransportConfiguration getTransportConfiguration() {
            return new TestTransportConfiguration();
        }
    };

    @AfterEach
    void shutdown() {
        configuration.shutdown();
    }

    @Test
    void streamClientDoesNotSendRequestsOnProtocolExecutors() {
        ExecutorService requestExecutor = configuration.createStreamClient().getConfiguration()
                .getRequestExecutorService();

        assertNotSame(configuration.getSyncProtocolExecutorService(), requestExecutor);
        assertNotSame(configuration.getAsyncProtocolExecutor(), requestExecutor);
        assertNotSame(configuration.getStreamServerExecutorService(), requestExecutor);
        assertNotSame(configuration.getMulticastReceiverExecutor(), requestExecutor);
        assertNotSame(configuration.getDatagramIOExecutor(), requestExecutor);
    }

    @Test
    @SuppressWarnings("rawtypes")
    void requestIsSentWhileAllProtocolThreadsAreBusy() throws Exception {
        ThreadPoolExecutor protocolExecutor = assertInstanceOf(ThreadPoolExecutor.class,
                configuration.getSyncProtocolExecutorService());
        // Once all core threads are busy, the protocol executor queues further tasks instead of starting them
        int protocolThreads = protocolExecutor.getCorePoolSize();
        CountDownLatch threadsBusy = new CountDownLatch(protocolThreads);
        CountDownLatch releaseThreads = new CountDownLatch(1);
        try {
            for (int i = 0; i < protocolThreads; i++) {
                protocolExecutor.execute(() -> {
                    threadsBusy.countDown();
                    try {
                        releaseThreads.await();
                    } catch (InterruptedException e) {
                        // The executor is stopped at the end of the test
                    }
                });
            }
            assertTrue(threadsBusy.await(WAIT_SECONDS, TimeUnit.SECONDS));
            StreamClient client = configuration.createStreamClient();

            assertSame(RESPONSE, client.sendRequest(REQUEST));
        } finally {
            releaseThreads.countDown();
        }
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shutdownStopsStreamClientExecutor() throws Exception {
        StreamClient client = configuration.createStreamClient();
        ExecutorService requestExecutor = client.getConfiguration().getRequestExecutorService();
        assertSame(RESPONSE, client.sendRequest(REQUEST));
        assertFalse(requestExecutor.isShutdown());

        configuration.shutdown();

        assertTrue(requestExecutor.isShutdown());
        assertTrue(requestExecutor.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS));
        assertNull(client.sendRequest(REQUEST));
    }

    @Test
    void eventsAreSentOnABoundedExecutorOfTheirOwn() throws Exception {
        ThreadPoolExecutor eventExecutor = assertInstanceOf(ThreadPoolExecutor.class,
                configuration.getEventDeliveryExecutor());
        assertNotSame(configuration.getSyncProtocolExecutorService(), eventExecutor);
        assertNotSame(configuration.getAsyncProtocolExecutor(), eventExecutor);
        assertNotSame(configuration.getStreamServerExecutorService(), eventExecutor);

        int threads = eventExecutor.getMaximumPoolSize();
        CountDownLatch threadsBusy = new CountDownLatch(threads);
        CountDownLatch releaseThreads = new CountDownLatch(1);
        try {
            for (int i = 0; i < threads; i++) {
                eventExecutor.execute(() -> {
                    threadsBusy.countDown();
                    try {
                        releaseThreads.await();
                    } catch (InterruptedException e) {
                        // The executor is stopped at the end of the test
                    }
                });
            }
            assertTrue(threadsBusy.await(WAIT_SECONDS, TimeUnit.SECONDS));
            int queueCapacity = eventExecutor.getQueue().remainingCapacity();
            for (int i = 0; i < queueCapacity; i++) {
                eventExecutor.execute(() -> {
                });
            }

            // Reported, so that the subscription whose event this is can be removed
            assertThrows(RejectedExecutionException.class, () -> configuration.executeInitialEvent(() -> {
            }));
        } finally {
            releaseThreads.countDown();
        }
    }

    @Test
    void shutdownStopsEventDeliveryExecutor() {
        ExecutorService eventExecutor = configuration.getEventDeliveryExecutor();
        assertFalse(eventExecutor.isShutdown());

        configuration.shutdown();

        assertTrue(eventExecutor.isShutdown());
    }

    /**
     * Creates stream clients that answer every request with {@link #RESPONSE}, on the executor of the
     * {@link StreamClientConfiguration} they are given.
     */
    static class TestTransportConfiguration
            implements TransportConfiguration<StreamClientConfiguration, StreamServerConfiguration> {

        @Override
        public StreamClient<StreamClientConfiguration> createStreamClient(ExecutorService executorService,
                StreamClientConfiguration configuration) {
            return new AbstractStreamClient<StreamClientConfiguration, Object>() {
                @Override
                public StreamClientConfiguration getConfiguration() {
                    return configuration;
                }

                @Override
                protected Object createRequest(StreamRequestMessage requestMessage) {
                    return requestMessage;
                }

                @Override
                protected Callable<StreamResponseMessage> createCallable(StreamRequestMessage requestMessage,
                        Object request) {
                    return () -> RESPONSE;
                }

                @Override
                protected void abort(Object request) {
                }

                @Override
                protected boolean logExecutionException(Throwable t) {
                    return false;
                }

                @Override
                public void stop() {
                }
            };
        }

        @Override
        public StreamServer<StreamServerConfiguration> createStreamServer(int listenerPort) {
            throw new UnsupportedOperationException();
        }
    }
}
