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
package org.jupnp.android;

import static org.junit.jupiter.api.Assertions.assertNotSame;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.transport.impl.NetworkAddressFactoryImpl;
import org.jupnp.transport.javax.servlet.ServletContainerAdapter;
import org.jupnp.transport.javax.servlet.ServletStreamServerConfigurationImpl;
import org.jupnp.transport.jetty9.Jetty9ServletContainer;
import org.jupnp.transport.spi.StreamServer;

class AndroidUpnpServiceConfigurationTest {

    private static final String SAX_DRIVER = "org.xml.sax.driver";

    private String saxDriver;

    @BeforeEach
    void rememberSaxDriver() {
        saxDriver = System.getProperty(SAX_DRIVER);
    }

    @AfterEach
    void restoreSaxDriver() {
        // The configuration sets a driver that only exists on Android
        if (saxDriver == null) {
            System.clearProperty(SAX_DRIVER);
        } else {
            System.setProperty(SAX_DRIVER, saxDriver);
        }
    }

    /**
     * A container hands all its requests to one UPnP stack.
     */
    @Test
    void eachConfigurationHasItsOwnServletContainer() {
        ServletContainerAdapter first = getServletContainer(new AndroidUpnpServiceConfiguration());
        ServletContainerAdapter second = getServletContainer(new AndroidUpnpServiceConfiguration());

        assertNotSame(first, second);
        assertNotSame(Jetty9ServletContainer.INSTANCE, first);
        assertNotSame(Jetty9ServletContainer.INSTANCE, second);
    }

    private static ServletContainerAdapter getServletContainer(AndroidUpnpServiceConfiguration configuration) {
        try {
            StreamServer<?> server = configuration.createStreamServer(new NoNetworkAddressFactory());
            return ((ServletStreamServerConfigurationImpl) server.getConfiguration()).getServletContainerAdapter();
        } finally {
            configuration.shutdown();
        }
    }

    /**
     * The server is only created and not bound, so this doesn't depend on the network interfaces of the host.
     */
    private static class NoNetworkAddressFactory extends NetworkAddressFactoryImpl {

        @Override
        protected boolean requiresNetworkInterface() {
            return false;
        }

        @Override
        protected void discoverNetworkInterfaces() {
        }

        @Override
        protected void discoverBindAddresses() {
        }
    }
}
