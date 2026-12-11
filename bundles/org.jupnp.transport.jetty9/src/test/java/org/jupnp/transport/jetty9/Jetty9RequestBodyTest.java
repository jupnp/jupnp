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

import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.servlet.ServletContextHandler;
import org.eclipse.jetty.servlet.ServletHolder;
import org.jupnp.transport.Router;
import org.jupnp.transport.StreamServerRequestBodyTest;
import org.jupnp.transport.javax.servlet.ServletStreamServerConfigurationImpl;
import org.jupnp.transport.javax.servlet.async.AsyncServlet;

/**
 * Runs {@link StreamServerRequestBodyTest} against the {@link AsyncServlet} of the <code>javax.servlet</code>
 * transport, in the Jetty 9 servlet container that {@link Jetty9ServletContainer} uses.
 */
class Jetty9RequestBodyTest extends StreamServerRequestBodyTest {

    private Server server;

    @Override
    protected int startServer(Router router, int requestBodyTimeoutSeconds) throws Exception {
        server = new Server();
        ServerConnector connector = new ServerConnector(server);
        connector.setHost("127.0.0.1");
        connector.setIdleTimeout(2L * TIMEOUT_MILLIS);
        server.addConnector(connector);
        // The asynchronous request timeout is what limits how long the servlet waits for a request body
        ServletStreamServerConfigurationImpl configuration = new ServletStreamServerConfigurationImpl(null, 0,
                requestBodyTimeoutSeconds);
        ServletContextHandler context = new ServletContextHandler(ServletContextHandler.NO_SESSIONS);
        context.addServlet(new ServletHolder(new AsyncServlet(router, configuration)), "/*");
        server.setHandler(context);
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
