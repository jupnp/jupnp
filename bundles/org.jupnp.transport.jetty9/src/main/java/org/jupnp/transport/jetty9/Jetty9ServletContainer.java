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

import java.io.IOException;
import java.util.concurrent.ExecutorService;

import javax.servlet.Servlet;

import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.NetworkConnector;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.servlet.ServletContextHandler;
import org.eclipse.jetty.servlet.ServletHolder;
import org.jupnp.transport.javax.servlet.ServletContainerAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A wrapper of a <code>org.eclipse.jetty.server.Server</code>.
 * <p>
 * This {@link ServletContainerAdapter} starts a Jetty 9.4.x instance on its own and stops it.
 * Only one single context and servlet is registered, to handle UPnP requests.
 * </p>
 * <p>
 * A container serves exactly one UPnP stack at a time: the requests of all connectors are handled by the first
 * servlet registered, and {@link #stopIfRunning()} stops all of them. The shared {@link #INSTANCE} is therefore
 * only suitable if a process never runs two stacks at once; otherwise give each stack its own instance.
 * </p>
 * <p>
 * This implementation is also used on Android, dependencies are <code>jetty-server</code> and
 * <code>jetty-servlet</code> Maven modules.
 * </p>
 *
 * @author Christian Bauer - initial contribution
 * @author Victor Toni - refactoring for JUPnP
 */
public class Jetty9ServletContainer implements ServletContainerAdapter {

    private final Logger logger = LoggerFactory.getLogger(Jetty9ServletContainer.class.getName());

    // Shared instance, for processes with a single UPnP stack
    public static final Jetty9ServletContainer INSTANCE = new Jetty9ServletContainer();

    protected Server server;

    /**
     * Creates a container with its own Jetty server, independent of the shared {@link #INSTANCE}.
     */
    public Jetty9ServletContainer() {
        resetServer();
    }

    @Override
    public synchronized void setExecutorService(ExecutorService executorService) {
        // the Jetty server has its own QueuedThreadPool
    }

    @Override
    public synchronized int addConnector(String host, int port) throws IOException {
        ServerConnector connector = new ServerConnector(server);
        connector.setHost(host);
        connector.setPort(port);

        // Open immediately so we can get the assigned local port
        connector.open();

        try {
            // Only add if open() succeeded
            server.addConnector(connector);

            // starts the connector if the server is started (server starts all connectors when started)
            if (server.isStarted()) {
                connector.start();
            }
        } catch (Exception e) {
            // connector.open() above already bound the server socket; close it explicitly so the port
            // isn't leaked if anything after that point fails.
            connector.close();
            logger.warn("Couldn't start connector: {}", connector, e);
            throw new RuntimeException("Couldn't start connector", e);
        }
        return connector.getLocalPort();
    }

    @Override
    public synchronized void registerServlet(String contextPath, Servlet servlet) {
        if (server.getHandler() != null) {
            logger.trace("Server handler is already set: {}", server.getHandler());
            return;
        }
        logger.info("Registering UPnP servlet under context path: {}", contextPath);
        ServletContextHandler servletHandler = new ServletContextHandler(ServletContextHandler.NO_SESSIONS);
        if (contextPath != null && !contextPath.isEmpty()) {
            servletHandler.setContextPath(contextPath);
        }
        final ServletHolder s = new ServletHolder(servlet);
        servletHandler.addServlet(s, "/*");
        server.setHandler(servletHandler);
    }

    @Override
    public synchronized void startIfNotRunning() {
        if (server.getConnectors().length == 0 || server.getHandler() == null) {
            // Stream servers call this from an executor task, which might only run after stopIfRunning() has
            // replaced the server. Starting that empty server would leave its threads running with nobody to stop
            // them, and a started server doesn't accept the servlet of the next registerServlet() call.
            logger.debug("Not starting Jetty server, it has no connector or no servlet");
            return;
        }
        if (!server.isStarted() && !server.isStarting()) {
            logger.info("Starting Jetty server... ");
            try {
                server.start();
            } catch (Exception e) {
                logger.error("Couldn't start Jetty server", e);
                throw new RuntimeException(e);
            }
        }
    }

    @Override
    public synchronized void stopIfRunning() {
        if (!server.isStopped() && !server.isStopping()) {
            logger.info("Stopping Jetty server...");
            try {
                server.stop();
            } catch (Exception e) {
                logger.error("Couldn't stop Jetty server", e);
                throw new RuntimeException(e);
            } finally {
                resetServer();
            }
        } else if (server.getConnectors().length > 0) {
            // addConnector() binds a connector's socket immediately via open(), independent of the server's own
            // start/stop lifecycle. If the server never started (e.g. router initialization failing after a
            // stream server's init() but before the executor runs it), close such connectors directly, otherwise
            // the bound port leaks.
            for (Connector connector : server.getConnectors()) {
                if (connector instanceof NetworkConnector) {
                    try {
                        ((NetworkConnector) connector).close();
                    } catch (Exception e) {
                        logger.warn("Couldn't close connector: {}", connector, e);
                    }
                }
            }
            resetServer();
        }
    }

    protected void resetServer() {
        server = new Server(); // Has its own QueuedThreadPool
    }
}
