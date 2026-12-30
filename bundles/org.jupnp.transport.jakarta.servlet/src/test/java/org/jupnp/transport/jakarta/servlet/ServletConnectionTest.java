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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Proxy;
import java.net.InetAddress;

import org.junit.jupiter.api.Test;
import org.jupnp.model.message.Connection;

import jakarta.servlet.http.HttpServletRequest;

/**
 * No mocking framework is declared for this module (see the {@code org.jupnp.bom.test} BOM), so the
 * {@link HttpServletRequest} is faked with a plain {@link Proxy} instance that only answers
 * {@code getRemoteAddr()} and {@code getLocalAddr()}.
 */
class ServletConnectionTest {

    // What the container answers, null for both once it has recycled the request
    private String remoteAddr = "192.0.2.66";
    private String localAddr = "192.0.2.1";

    private final HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[] { HttpServletRequest.class },
            (proxy, method, args) -> "getRemoteAddr".equals(method.getName()) ? remoteAddr
                    : "getLocalAddr".equals(method.getName()) ? localAddr : null);

    @Test
    void addressesOutliveTheRequest() throws Exception {
        Connection connection = new ServletConnection(request);
        remoteAddr = null;
        localAddr = null;

        assertEquals(InetAddress.getByName("192.0.2.66"), connection.getRemoteAddress());
        assertEquals(InetAddress.getByName("192.0.2.1"), connection.getLocalAddress());
    }

    @Test
    void unknownAddressIsNotLoopback() {
        remoteAddr = null;
        localAddr = "";
        Connection connection = new ServletConnection(request);

        assertNull(connection.getRemoteAddress());
        assertNull(connection.getLocalAddress());
    }
}
