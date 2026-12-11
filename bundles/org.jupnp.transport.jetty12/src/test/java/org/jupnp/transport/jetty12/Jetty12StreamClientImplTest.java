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
package org.jupnp.transport.jetty12;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;
import org.jupnp.transport.impl.StreamClientConfigurationImpl;

/**
 * Tests for {@link Jetty12StreamClientImpl}.
 */
class Jetty12StreamClientImplTest {

    /**
     * The hosts and ports of outgoing requests are chosen by peers (e.g. the LOCATION of an SSDP announcement), the
     * client must not keep a Jetty destination for each of them forever.
     */
    @Test
    void idleDestinationsAreRemoved() throws Exception {
        ExecutorService executor = Executors.newCachedThreadPool();
        Jetty12StreamClientImpl client = new Jetty12StreamClientImpl(new StreamClientConfigurationImpl(executor));
        try {
            client.httpClient.resolveDestination(client.httpClient.newRequest(URI.create("http://127.0.0.1:8080/")));
            assertEquals(1, client.httpClient.getDestinations().size());

            long deadline = System.nanoTime() + 30_000_000_000L;
            while (!client.httpClient.getDestinations().isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(500);
            }
            assertEquals(0, client.httpClient.getDestinations().size());
        } finally {
            client.stop();
            executor.shutdownNow();
        }
    }

    /**
     * A slow response is valid until the configured request timeout, the connection must not be closed as idle
     * before.
     */
    @Test
    void idleTimeoutIsNotShorterThanRequestTimeout() throws Exception {
        assertEquals(60_000, idleTimeout(10));
        assertEquals(60_000, idleTimeout(55));
        assertEquals(95_000, idleTimeout(90));
    }

    private static long idleTimeout(int timeoutSeconds) throws Exception {
        ExecutorService executor = Executors.newCachedThreadPool();
        Jetty12StreamClientImpl client = new Jetty12StreamClientImpl(
                new StreamClientConfigurationImpl(executor, timeoutSeconds));
        try {
            return client.httpClient.getIdleTimeout();
        } finally {
            client.stop();
            executor.shutdownNow();
        }
    }
}
