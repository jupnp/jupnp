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
package org.jupnp.transport.jetty9;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

import javax.servlet.http.HttpServlet;

import org.junit.jupiter.api.Test;

/**
 * Tests for {@link Jetty9ServletContainer}.
 *
 * @author Holger Friedrich - Initial contribution
 */
class Jetty9ServletContainerTest {

    /**
     * addConnector() binds the port immediately. If the shared server is never started (e.g. router
     * initialization failing before the stream servers are executed), stopIfRunning() still has to release it.
     */
    @Test
    void stopIfRunningClosesConnectorOpenedBeforeServerStarted() throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        int port = Jetty9ServletContainer.INSTANCE.addConnector(loopback.getHostAddress(), 0);
        assertTrue(port > 0);

        Jetty9ServletContainer.INSTANCE.stopIfRunning();

        // the port must be free again
        try (ServerSocket socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress(loopback, port));
        }
    }

    /**
     * The stream servers call startIfNotRunning() from an executor. If that call only arrives after stopIfRunning(),
     * it must not start the replacement server: nobody would stop it and no servlet could be registered on it.
     */
    @Test
    void startIfNotRunningAfterStopIfRunningDoesNotStartEmptyServer() throws Exception {
        Jetty9ServletContainer container = Jetty9ServletContainer.INSTANCE;
        String loopback = InetAddress.getLoopbackAddress().getHostAddress();

        try {
            container.addConnector(loopback, 0);
            container.registerServlet("", new HttpServlet() {
            });
            container.stopIfRunning();

            // the late call of a stream server that has been stopped already
            container.startIfNotRunning();
            assertFalse(container.server.isRunning());

            // the container is still usable
            container.addConnector(loopback, 0);
            container.registerServlet("", new HttpServlet() {
            });
            container.startIfNotRunning();
            assertTrue(container.server.isStarted());
        } finally {
            container.stopIfRunning();
        }
    }
}
