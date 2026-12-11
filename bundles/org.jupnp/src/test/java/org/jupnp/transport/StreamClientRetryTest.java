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

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.transport.impl.StreamClientConfigurationImpl;
import org.jupnp.transport.spi.AbstractStreamClient;

class StreamClientRetryTest {

    @Test
    void evictsOldestFailureWhenRetryStateReachesCapacity() throws InterruptedException {
        var executor = Executors.newSingleThreadExecutor();
        try {
            var configuration = new StreamClientConfigurationImpl(executor, 5, 0, 60, 1);
            var attempts = new AtomicInteger();
            var client = new AbstractStreamClient<StreamClientConfigurationImpl, StreamRequestMessage>() {
                @Override
                public StreamClientConfigurationImpl getConfiguration() {
                    return configuration;
                }

                @Override
                protected StreamRequestMessage createRequest(StreamRequestMessage request) {
                    return request;
                }

                @Override
                protected Callable<StreamResponseMessage> createCallable(StreamRequestMessage message,
                        StreamRequestMessage request) {
                    return () -> {
                        attempts.incrementAndGet();
                        throw new IOException("Test request failed");
                    };
                }

                @Override
                protected void abort(StreamRequestMessage request) {
                }

                @Override
                protected boolean logExecutionException(Throwable failure) {
                    return true;
                }

                @Override
                public void stop() {
                }
            };

            var oldest = request(0);
            client.sendRequest(oldest);
            client.sendRequest(oldest);
            assertEquals(1, attempts.get());

            for (int i = 1; i <= 100; i++) {
                client.sendRequest(request(i));
            }
            client.sendRequest(request(100));
            assertEquals(101, attempts.get());

            client.sendRequest(oldest);
            assertEquals(102, attempts.get());
        } finally {
            executor.shutdownNow();
        }
    }

    private StreamRequestMessage request(int id) {
        return new StreamRequestMessage(UpnpRequest.Method.GET, URI.create("http://example.invalid/" + id));
    }
}
