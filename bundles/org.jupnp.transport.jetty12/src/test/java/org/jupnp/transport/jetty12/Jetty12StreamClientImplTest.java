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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.header.SoapActionHeader;
import org.jupnp.model.message.header.UpnpHeader;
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

    /**
     * Some devices only accept the spelling of the SOAP specification, although the names of HTTP headers are
     * case-insensitive.
     */
    @Test
    void soapActionHeaderIsSentWithNameOfSoapSpecification() throws Exception {
        ExecutorService executor = Executors.newCachedThreadPool();
        Jetty12StreamClientImpl client = new Jetty12StreamClientImpl(new StreamClientConfigurationImpl(executor));
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            serverSocket.setSoTimeout(30_000);
            // Not an HttpServer, as it changes the names of the received headers
            Future<List<String>> receivedLines = executor.submit(() -> receiveRequest(serverSocket));

            StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.POST,
                    new URI("http", null, serverSocket.getInetAddress().getHostAddress(), serverSocket.getLocalPort(),
                            "/control", null, null),
                    "<body/>");
            request.getHeaders().add(UpnpHeader.Type.SOAPACTION,
                    new SoapActionHeader(URI.create("urn:schemas-upnp-org:service:SwitchPower:1#SetTarget")));
            assertNotNull(client.sendRequest(request));

            List<String> lines = receivedLines.get(30, TimeUnit.SECONDS);
            assertTrue(lines.contains("SOAPAction: \"urn:schemas-upnp-org:service:SwitchPower:1#SetTarget\""),
                    lines.toString());
        } finally {
            client.stop();
            executor.shutdownNow();
        }
    }

    private static List<String> receiveRequest(ServerSocket serverSocket) throws IOException {
        try (Socket socket = serverSocket.accept()) {
            socket.setSoTimeout(30_000);
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
            List<String> lines = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                lines.add(line);
            }
            socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    .getBytes(StandardCharsets.ISO_8859_1));
            return lines;
        }
    }
}
