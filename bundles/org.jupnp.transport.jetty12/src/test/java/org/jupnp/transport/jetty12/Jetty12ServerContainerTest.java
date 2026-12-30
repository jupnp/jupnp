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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URL;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.UpnpServiceConfiguration;
import org.jupnp.mock.MockProtocolFactory;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.transport.spi.StreamServer;
import org.jupnp.transport.spi.UpnpStream;

/**
 * Verifies that {@link Jetty12StreamServerImpl} instances for multiple bind addresses share one underlying
 * {@link Jetty12ServerContainer}/Jetty server instead of each starting its own, mirroring the Jetty 9 transport's
 * shared-server behaviour.
 *
 * @author Holger Friedrich - initial contribution
 */
class Jetty12ServerContainerTest {

    @Test
    void multipleBindAddressesShareOneServer() throws Exception {
        UpnpServiceConfiguration configuration = new MockUpnpServiceConfiguration(false, true);
        MockRouter router = new MockRouter(configuration, new MockProtocolFactory()) {
            @Override
            public void received(UpnpStream stream) {
                stream.run();
            }
        };

        StreamServer<Jetty12StreamServerConfigurationImpl> serverA = new Jetty12StreamServerImpl(
                new Jetty12StreamServerConfigurationImpl(0));
        StreamServer<Jetty12StreamServerConfigurationImpl> serverB = new Jetty12StreamServerImpl(
                new Jetty12StreamServerConfigurationImpl(0));

        try {
            InetAddress loopback = InetAddress.getByName("127.0.0.1");
            serverA.init(loopback, router);
            serverB.init(loopback, router);

            // Each address gets its own connector, on its own assigned port...
            assertTrue(serverA.getPort() > 0);
            assertTrue(serverB.getPort() > 0);
            assertNotEquals(serverA.getPort(), serverB.getPort());

            // ...but both connectors were added to the same shared Jetty server, not one server each.
            assertEquals(2, Jetty12ServerContainer.INSTANCE.server.getConnectors().length);

            configuration.getStreamServerExecutorService().execute(serverA);
            configuration.getStreamServerExecutorService().execute(serverB);
            Thread.sleep(500);

            assertTrue(Jetty12ServerContainer.INSTANCE.server.isStarted());
        } finally {
            serverA.stop();
            serverB.stop();
            Thread.sleep(200);
        }

        assertTrue(Jetty12ServerContainer.INSTANCE.server.isStopped());
    }

    @Test
    void stopIfRunningClosesConnectorOpenedBeforeServerStarted() throws Exception {
        UpnpServiceConfiguration configuration = new MockUpnpServiceConfiguration(false, true);
        MockRouter router = new MockRouter(configuration, new MockProtocolFactory());

        StreamServer<Jetty12StreamServerConfigurationImpl> server = new Jetty12StreamServerImpl(
                new Jetty12StreamServerConfigurationImpl(0));

        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        server.init(loopback, router);
        int port = server.getPort();
        assertTrue(port > 0);

        // Never calling server.run() mirrors a router whose initialization fails after init() opened a
        // connector but before the executor actually starts the shared Jetty server.
        assertTrue(Jetty12ServerContainer.INSTANCE.server.isStopped());
        assertEquals(1, Jetty12ServerContainer.INSTANCE.server.getConnectors().length);

        server.stop();

        assertEquals(0, Jetty12ServerContainer.INSTANCE.server.getConnectors().length);

        // The port must be free again -- a fresh connector can rebind it.
        StreamServer<Jetty12StreamServerConfigurationImpl> rebound = new Jetty12StreamServerImpl(
                new Jetty12StreamServerConfigurationImpl(port));
        try {
            rebound.init(loopback, router);
            assertEquals(port, rebound.getPort());
        } finally {
            rebound.stop();
        }
    }

    /**
     * The handler of a container passes all requests to one router. A connector for the router of another UPnP
     * stack must be refused, its requests would be answered by the first stack.
     */
    @Test
    void addConnectorRefusesTheRouterOfAnotherStack() throws Exception {
        UpnpServiceConfiguration configuration = new MockUpnpServiceConfiguration(false, true);
        MockRouter router = new MockRouter(configuration, new MockProtocolFactory());
        MockRouter otherRouter = new MockRouter(configuration, new MockProtocolFactory());

        Jetty12ServerContainer container = new Jetty12ServerContainer();
        try {
            container.addConnector("127.0.0.1", 0, router);
            container.addConnector("127.0.0.1", 0, router);

            assertThrows(IllegalStateException.class, () -> container.addConnector("127.0.0.1", 0, otherRouter));
            assertEquals(2, container.server.getConnectors().length);
        } finally {
            container.stopIfRunning();
        }
    }

    /**
     * A router whose first connector could not be opened is not served by the container. It must not keep the
     * container from serving the next router, e.g. the one of a restarted UPnP stack.
     */
    @Test
    void addConnectorAcceptsAnotherRouterIfNoConnectorWasOpened() throws Exception {
        UpnpServiceConfiguration configuration = new MockUpnpServiceConfiguration(false, true);
        MockRouter router = new MockRouter(configuration, new MockProtocolFactory());
        AtomicInteger received = new AtomicInteger();
        MockRouter otherRouter = new MockRouter(configuration, new MockProtocolFactory()) {
            @Override
            public void received(UpnpStream stream) {
                received.incrementAndGet();
                stream.run();
            }
        };

        Jetty12ServerContainer container = new Jetty12ServerContainer();
        try {
            try (ServerSocket occupied = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                assertThrows(IOException.class,
                        () -> container.addConnector("127.0.0.1", occupied.getLocalPort(), router));
            }
            assertEquals(0, container.server.getConnectors().length);

            int port = container.addConnector("127.0.0.1", 0, otherRouter);
            container.startIfNotRunning();
            HttpURLConnection connection = (HttpURLConnection) new URL("http", "127.0.0.1", port, "/").openConnection();
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.getResponseCode();
            connection.disconnect();
            assertEquals(1, received.get());
        } finally {
            container.stopIfRunning();
        }
    }

    /**
     * The stream servers call startIfNotRunning() from an executor. If that call only arrives after stopIfRunning(),
     * it must not start the replacement server: nobody would stop it and no handler could be set on it.
     */
    @Test
    void startIfNotRunningAfterStopIfRunningDoesNotStartEmptyServer() throws Exception {
        UpnpServiceConfiguration configuration = new MockUpnpServiceConfiguration(false, true);
        MockRouter router = new MockRouter(configuration, new MockProtocolFactory());
        InetAddress loopback = InetAddress.getByName("127.0.0.1");

        StreamServer<Jetty12StreamServerConfigurationImpl> stopped = new Jetty12StreamServerImpl(
                new Jetty12StreamServerConfigurationImpl(0));
        StreamServer<Jetty12StreamServerConfigurationImpl> next = new Jetty12StreamServerImpl(
                new Jetty12StreamServerConfigurationImpl(0));
        try {
            stopped.init(loopback, router);
            stopped.stop();

            // the late call of a stream server that has been stopped already
            stopped.run();
            assertFalse(Jetty12ServerContainer.INSTANCE.server.isRunning());

            // the container is still usable
            next.init(loopback, router);
            next.run();
            assertTrue(Jetty12ServerContainer.INSTANCE.server.isStarted());
        } finally {
            next.stop();
        }
    }
}
