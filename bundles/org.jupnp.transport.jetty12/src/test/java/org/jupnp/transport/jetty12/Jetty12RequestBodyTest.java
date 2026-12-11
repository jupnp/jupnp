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

import java.util.concurrent.TimeUnit;

import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.jupnp.transport.Router;
import org.jupnp.transport.StreamServerRequestBodyTest;

/**
 * Runs {@link StreamServerRequestBodyTest} against the handler that {@link Jetty12ServerContainer} registers.
 */
class Jetty12RequestBodyTest extends StreamServerRequestBodyTest {

    private Server server;

    @Override
    protected int startServer(Router router, int requestBodyTimeoutSeconds) throws Exception {
        server = new Server();
        ServerConnector connector = new ServerConnector(server);
        connector.setHost("127.0.0.1");
        connector.setIdleTimeout(2L * TIMEOUT_MILLIS);
        server.addConnector(connector);
        server.setHandler(
                new Jetty12ServerContainer.UpnpHandler(router, TimeUnit.SECONDS.toMillis(requestBodyTimeoutSeconds)));
        server.start();
        return connector.getLocalPort();
    }

    @Override
    protected void stopServer() throws Exception {
        if (server != null) {
            server.stop();
        }
    }
}
