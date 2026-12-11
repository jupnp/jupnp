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
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.transport.impl.StreamClientConfigurationImpl;

import com.sun.net.httpserver.HttpServer;

/**
 * Tests for the cookie handling of {@link Jetty12StreamClientImpl}.
 */
class Jetty12StreamClientCookieTest {

    /**
     * The stream client is shared by the requests to all devices, what one of them sends in a response must
     * not end up in later requests.
     */
    @Test
    void cookiesAreNeitherStoredNorSent() throws Exception {
        List<String> receivedCookieHeaders = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            receivedCookieHeaders.add(String.valueOf(exchange.getRequestHeaders().getFirst("Cookie")));
            exchange.getResponseHeaders().add("Set-Cookie", "own=1; Path=/");
            exchange.getResponseHeaders().add("Set-Cookie", "foreign=1; Path=/; Domain=127.0.0.1");
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        ExecutorService executor = Executors.newCachedThreadPool();
        Jetty12StreamClientImpl client = new Jetty12StreamClientImpl(new StreamClientConfigurationImpl(executor));
        try {
            int port = server.getAddress().getPort();
            for (String host : Arrays.asList("localhost", "localhost", "127.0.0.1")) {
                assertNotNull(client.sendRequest(new StreamRequestMessage(UpnpRequest.Method.GET,
                        URI.create("http://" + host + ":" + port + "/descriptor.xml"))));
            }
            assertEquals(Arrays.asList("null", "null", "null"), receivedCookieHeaders);
        } finally {
            client.stop();
            executor.shutdownNow();
            server.stop(0);
        }
    }
}
