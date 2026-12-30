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

import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.UpnpServiceConfiguration;
import org.jupnp.mock.MockProtocolFactory;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.transport.TransportConfiguration;
import org.jupnp.transport.TransportConfigurationProvider;
import org.jupnp.transport.spi.StreamServer;
import org.jupnp.transport.spi.UpnpStream;

/**
 * Tests for {@link Jetty12TransportConfiguration}.
 */
class Jetty12TransportConfigurationTest {

    /**
     * Two UPnP stacks can run in one process, e.g. one per network with different devices. Each discovers a
     * transport configuration of its own, and a request must be handed to the router of the stack whose stream
     * server received it, not to the router of the stack that was started first.
     */
    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void streamServersOfTwoStacksServeTheirOwnRouter() throws Exception {
        UpnpServiceConfiguration configuration = new MockUpnpServiceConfiguration(false, true);
        CountingRouter firstRouter = new CountingRouter(configuration);
        CountingRouter secondRouter = new CountingRouter(configuration);

        TransportConfiguration firstStack = TransportConfigurationProvider.getDefaultTransportConfiguration();
        TransportConfiguration secondStack = TransportConfigurationProvider.getDefaultTransportConfiguration();
        assertEquals(Jetty12TransportConfiguration.class, firstStack.getClass());
        assertEquals(Jetty12TransportConfiguration.class, secondStack.getClass());

        StreamServer firstServer = firstStack.createStreamServer(0);
        StreamServer secondServer = secondStack.createStreamServer(0);
        try {
            InetAddress loopback = InetAddress.getLoopbackAddress();
            firstServer.init(loopback, firstRouter);
            secondServer.init(loopback, secondRouter);
            firstServer.run();
            secondServer.run();

            request(loopback, secondServer.getPort());
            assertEquals(0, firstRouter.received.get());
            assertEquals(1, secondRouter.received.get());

            request(loopback, firstServer.getPort());
            assertEquals(1, firstRouter.received.get());
            assertEquals(1, secondRouter.received.get());

            // Stopping one stack, which might take long and end after another one has started, leaves the other alone
            firstServer.stop();
            request(loopback, secondServer.getPort());
            assertEquals(2, secondRouter.received.get());
        } finally {
            firstServer.stop();
            secondServer.stop();
        }
    }

    private static void request(InetAddress address, int port) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL("http", address.getHostAddress(), port, "/")
                .openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        try {
            connection.getResponseCode();
        } finally {
            connection.disconnect();
        }
    }

    private static class CountingRouter extends MockRouter {

        final AtomicInteger received = new AtomicInteger();

        CountingRouter(UpnpServiceConfiguration configuration) {
            super(configuration, new MockProtocolFactory());
        }

        @Override
        public void received(UpnpStream stream) {
            received.incrementAndGet();
            stream.run();
        }
    }
}
