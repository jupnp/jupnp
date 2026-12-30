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
package org.jupnp.transport.jakarta.servlet;

import java.net.InetAddress;
import java.net.UnknownHostException;

import org.jupnp.model.message.Connection;

import jakarta.servlet.http.HttpServletRequest;

/**
 * UPNP Connection implementation using a {@link HttpServletRequest}.
 *
 * @author Christian Bauer - Initial javax.servlet based implementation
 * @author Holger Friedrich - Updated for the jakarta.servlet based implementation
 */
public class ServletConnection implements Connection {

    protected HttpServletRequest request;

    // Read once: the container may recycle the request while it is still being processed (e.g. after the
    // asynchronous timeout) and no longer knows the addresses of the connection then
    private final String remoteAddress;
    private final String localAddress;

    public ServletConnection(HttpServletRequest request) {
        this.request = request;
        this.remoteAddress = request.getRemoteAddr();
        this.localAddress = request.getLocalAddr();
    }

    public HttpServletRequest getRequest() {
        return request;
    }

    @Override
    public boolean isOpen() {
        return isConnectionOpen(getRequest());
    }

    /**
     * @return The address as it was when this connection was created, <code>null</code> if the container did
     *         not know it.
     */
    @Override
    public InetAddress getRemoteAddress() {
        return toInetAddress(remoteAddress);
    }

    /**
     * @return The address as it was when this connection was created, <code>null</code> if the container did
     *         not know it.
     */
    @Override
    public InetAddress getLocalAddress() {
        return toInetAddress(localAddress);
    }

    private static InetAddress toInetAddress(String address) {
        if (address == null || address.isEmpty()) {
            // InetAddress#getByName(String) would return the loopback address
            return null;
        }
        try {
            return InetAddress.getByName(address);
        } catch (UnknownHostException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Override this method if you can check, at a low level, if the client
     * connection is still open for the given request. This will likely require
     * access to proprietary APIs of your servlet container to obtain the
     * socket/channel for the given request.
     *
     * @return By default <code>true</code>.
     */
    protected boolean isConnectionOpen(HttpServletRequest request) {
        return true;
    }
}
