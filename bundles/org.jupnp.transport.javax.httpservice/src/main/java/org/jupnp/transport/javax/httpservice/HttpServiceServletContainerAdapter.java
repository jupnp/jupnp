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
package org.jupnp.transport.javax.httpservice;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Dictionary;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.jupnp.transport.javax.servlet.ServletContainerAdapter;
import org.jupnp.transport.javax.servlet.async.AsyncServlet;
import org.osgi.framework.BundleContext;
import org.osgi.service.http.HttpService;
import org.osgi.service.http.NamespaceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This is a servlet container adapter for an OSGi http service.
 * An instance is bound to one {@link HttpService}; when the http service is replaced (e.g. the http runtime is
 * restarted), a new adapter has to be created for the new service.
 * <p>
 * The http service is already listening, usually on every address of the host, so {@link #addConnector} can't bind
 * anything. Since the addresses the router selected are all that limits who can reach the unauthenticated callback
 * servlet, its {@link org.osgi.service.http.HttpContext} instead refuses requests that were received on any other
 * local address (e.g. an IPv6 address, or an interface excluded in the configuration) -- a stream server with its
 * own connectors wouldn't even have accepted the connection.
 * </p>
 *
 * @author Kai Kreuzer
 * @author Ivan Iliev - No longer a singleton
 * @author Holger Friedrich - Bind to a single HttpService instead of a static singleton
 *
 */
public class HttpServiceServletContainerAdapter implements ServletContainerAdapter {

    private final Logger logger = LoggerFactory.getLogger(HttpServiceServletContainerAdapter.class);

    private final HttpService httpService;
    private final BundleContext context;
    /**
     * The local addresses the callback servlet is served on, see {@link #addConnector} and
     * {@link #isConnectorAddress}.
     */
    private final Set<InetAddress> connectorAddresses = ConcurrentHashMap.newKeySet();
    /**
     * Whether the callback servlet is served on every local address, see {@link #addConnector}.
     */
    private volatile boolean anyConnectorAddress;
    private String contextPath;

    HttpServiceServletContainerAdapter(HttpService httpService, BundleContext context) {
        this.httpService = httpService;
        this.context = context;
    }

    @Override
    public void setExecutorService(ExecutorService executorService) {
    }

    /**
     * Nothing can be bound on the http service, so {@code host} is remembered as a local address the callback servlet
     * is served on instead, see {@link #isConnectorAddress}. With an explicit {@code port} (a configured proxy port or
     * callback URI) requests reach the http service through whatever the operator put in front of it, possibly on
     * another local address such as loopback, so the local address is not restricted then.
     */
    @Override
    public int addConnector(String host, int port) throws IOException {
        if (port == -1) {
            try {
                port = Integer.parseInt(context.getProperty("org.osgi.service.http.port"));
            } catch (NumberFormatException e) {
            }
            InetAddress address = InetAddress.getByName(host);
            if (address.isAnyLocalAddress()) {
                anyConnectorAddress = true;
            } else {
                connectorAddresses.add(address);
            }
        } else {
            anyConnectorAddress = true;
        }
        return port;
    }

    /**
     * @return whether {@code localAddress}, the local address a request was received on, is one a connector was added
     *         for, see {@link #addConnector} -- a stream server with its own connectors wouldn't even have accepted a
     *         connection on any other address
     */
    private boolean isConnectorAddress(String localAddress) {
        if (anyConnectorAddress) {
            return true;
        }
        try {
            return connectorAddresses.contains(InetAddress.getByName(localAddress));
        } catch (UnknownHostException e) {
            return false;
        }
    }

    @Override
    public synchronized void registerServlet(String contextPath, Servlet servlet) {
        if (this.contextPath == null) {
            Dictionary<Object, Object> params = new Properties();
            try {
                logger.info("Registering UPnP callback servlet as {}", contextPath);
                if (servlet instanceof AsyncServlet) {
                    params.put("async-supported", "true");
                }
                httpService.registerServlet(contextPath, servlet, params, new DisableAuthenticationHttpContext() {
                    @Override
                    public boolean handleSecurity(HttpServletRequest request, HttpServletResponse response)
                            throws IOException {
                        if (!isConnectorAddress(request.getLocalAddr())) {
                            logger.debug("Refusing request received on {}, not an address UPnP is served on",
                                    request.getLocalAddr());
                            response.sendError(HttpServletResponse.SC_NOT_FOUND);
                            return false;
                        }
                        return super.handleSecurity(request, response);
                    }
                });
                this.contextPath = contextPath;
            } catch (ServletException | NamespaceException | IllegalStateException e) {
                logger.error("Failed to register UPnP servlet!", e);
            }
        }
    }

    @Override
    public void startIfNotRunning() {
    }

    @Override
    public synchronized void stopIfRunning() {
        try {
            if (this.contextPath != null) {
                httpService.unregister(this.contextPath);
            }
        } finally {
            // e.g. an already stopping http runtime might refuse the unregistration, don't try again
            this.contextPath = null;
            connectorAddresses.clear();
            anyConnectorAddress = false;
        }
    }
}
