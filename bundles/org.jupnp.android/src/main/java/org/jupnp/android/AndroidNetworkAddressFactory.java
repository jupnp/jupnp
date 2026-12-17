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

import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.NetworkInterface;

import org.jupnp.transport.impl.NetworkAddressFactoryImpl;
import org.jupnp.transport.spi.InitializationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This factory tries to work around and patch some Android bugs.
 *
 * @author Michael Pujos
 * @author Christian Bauer
 */
public class AndroidNetworkAddressFactory extends NetworkAddressFactoryImpl {

    // Used during superclass construction, before instance fields are initialized.
    private static final Logger LOGGER = LoggerFactory.getLogger(AndroidNetworkAddressFactory.class);

    public AndroidNetworkAddressFactory(int streamListenPort, int multicastResponsePort) {
        super(streamListenPort, multicastResponsePort);
    }

    @Override
    protected boolean requiresNetworkInterface() {
        return false;
    }

    @Override
    protected boolean isUsableAddress(NetworkInterface networkInterface, InetAddress address) {
        if (!super.isUsableAddress(networkInterface, address)) {
            return false;
        }

        // The addresses of a network interface have no host name, so InetAddress.getHostName does a reverse DNS lookup.
        // Set the host name to prevent this, it can be slow and is not allowed on the main thread.
        try {
            Field holderField = InetAddress.class.getDeclaredField("holder");
            holderField.setAccessible(true);
            Object holder = holderField.get(address);
            Field hostNameField = holder.getClass().getDeclaredField("hostName");
            hostNameField.setAccessible(true);
            hostNameField.set(holder, address.getHostAddress());
            return true;
        } catch (Exception e) {
            LOGGER.error("Failed to set the host name of {} to prevent a DNS lookup", address, e);
            return false;
        }
    }

    @Override
    protected void discoverNetworkInterfaces() throws InitializationException {
        try {
            super.discoverNetworkInterfaces();
        } catch (Exception e) {
            // A network interface can disappear while it is analyzed, for example when switching networks
            LOGGER.warn("Exception while enumerating network interfaces, trying once more", e);
            super.discoverNetworkInterfaces();
        }
    }
}
