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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.jetty.http.HttpURI;
import org.eclipse.jetty.io.Connection;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.Callback;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jupnp.mock.MockProtocolFactory;
import org.jupnp.mock.MockRouter;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.protocol.ReceivingSync;
import org.jupnp.transport.spi.UpnpStream;

class Jetty12UpnpStreamTest {

    /** Upper bound for events that happen at once unless the test fails. */
    static final long WAIT_SECONDS = 30;

    @Test
    void rejectionClosesTheExchangeOnceAndPreventsQueuedWorkFromStarting() {
        List<Throwable> failures = new ArrayList<>();
        IOException rejection = new IOException("Stream was rejected");
        Jetty12UpnpStream stream = new Jetty12UpnpStream(null, null, null,
                Callback.from(() -> fail("Rejected exchange succeeded"), failures::add));

        stream.rejected(rejection);
        stream.rejected(new IOException("Connection already closed"));
        stream.run();

        assertEquals(1, failures.size());
        assertSame(rejection, failures.get(0));
    }

    /**
     * Jetty does not reject line separators above ASCII in the query of a request.
     */
    @ParameterizedTest
    @CsvSource({ "GET, /x?a\u0085forged", "GET, /x?a\u009Bforged", "GET, /x?a\u2028forged", "GET, /x?a\u2029forged",
            "FORGED\u0085, /" })
    void messageOfInvalidRequestIsSingleLine(String method, String pathQuery) {
        HttpURI uri = HttpURI.from("http", "127.0.0.1", 80, pathQuery);
        assertEquals(pathQuery, uri.getPathQuery());
        Request request = (Request) Proxy.newProxyInstance(Request.class.getClassLoader(),
                new Class<?>[] { Request.class }, (proxy, invoked, args) -> {
                    switch (invoked.getName()) {
                        case "getMethod":
                            return method;
                        case "getHttpURI":
                            return uri;
                        default:
                            throw new AssertionError(invoked);
                    }
                });
        List<Throwable> failures = new ArrayList<>();
        Jetty12UpnpStream stream = new Jetty12UpnpStream(null, request, null,
                Callback.from(() -> fail("Invalid request was processed"), failures::add));

        stream.run();

        // The stream logs the same exception
        assertEquals(1, failures.size());
        String message = failures.get(0).getMessage();
        assertTrue(message.toLowerCase().contains("forged"), message);
        assertFalse(message.matches("(?s).*[\\p{Cc}\u0080-\u009F\u2028\u2029].*"), message);
        assertNull(failures.get(0).getCause());
    }

    @Test
    void errorInStartedStreamFailsTheExchangeAndReleasesTheConnection() throws Exception {
        CompletableFuture<Throwable> thrownByStream = new CompletableFuture<>();
        MockRouter router = new MockRouter(null, new MockProtocolFactory() {
            @Override
            @SuppressWarnings("rawtypes")
            public ReceivingSync createReceivingSync(StreamRequestMessage requestMessage) {
                return new ReceivingSync<StreamRequestMessage, StreamResponseMessage>(null, requestMessage) {
                    @Override
                    protected StreamResponseMessage executeSync() {
                        // As if processing a deeply nested request body
                        throw new StackOverflowError("Test");
                    }
                };
            }
        }) {
            @Override
            public void received(UpnpStream stream) {
                // Like the stream server executor, run the stream on a thread of its own
                new Thread(() -> {
                    try {
                        stream.run();
                        thrownByStream.complete(null);
                    } catch (Throwable t) {
                        thrownByStream.complete(t);
                    }
                }).start();
            }
        };

        Jetty12StreamServerImpl server = new Jetty12StreamServerImpl(new Jetty12StreamServerConfigurationImpl(0));
        try {
            InetAddress loopback = InetAddress.getByName("127.0.0.1");
            server.init(loopback, router);
            ServerConnector connector = null;
            for (Connector candidate : Jetty12ServerContainer.INSTANCE.server.getConnectors()) {
                if (candidate instanceof ServerConnector serverConnector
                        && serverConnector.getLocalPort() == server.getPort()) {
                    connector = serverConnector;
                }
            }
            assertNotNull(connector);
            // Not even an idle timeout completes an exchange whose stream has started
            connector.setIdleTimeout(500);
            CountDownLatch connectionClosed = new CountDownLatch(1);
            connector.addEventListener(new Connection.Listener() {
                @Override
                public void onClosed(Connection connection) {
                    connectionClosed.countDown();
                }
            });
            server.run();

            try (Socket socket = new Socket(loopback, server.getPort())) {
                socket.setSoTimeout((int) TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
                OutputStream out = socket.getOutputStream();
                out.write("GET /dev/desc.xml HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                String statusLine = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)).readLine();
                assertNotNull(statusLine);
                assertTrue(statusLine.startsWith("HTTP/1.1 500 "), statusLine);
            }

            // The server lets go of the connection once the client has closed it
            assertTrue(connectionClosed.await(WAIT_SECONDS, TimeUnit.SECONDS));
            // The Error still reaches the thread that ran the stream
            assertInstanceOf(StackOverflowError.class, thrownByStream.get(WAIT_SECONDS, TimeUnit.SECONDS));
        } finally {
            server.stop();
        }
    }
}
