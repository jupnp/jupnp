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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.List;

import org.junit.jupiter.api.Test;

class AndroidNetworkAddressFactoryTest {

    @Test
    void localAddressIsInSubnetOfRemoteAddress() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        InetAddress otherAddress = InetAddress.getByName("192.0.2.1");
        NetworkInterface networkInterface = NetworkInterface.getByInetAddress(loopback);
        assumeTrue(networkInterface != null, "IPv4 loopback interface is required");

        AndroidNetworkAddressFactory factory = new AndroidNetworkAddressFactory(0, 0) {
            @Override
            protected void discoverNetworkInterfaces() {
                networkInterfaces.add(networkInterface);
            }

            @Override
            protected void discoverBindAddresses() {
                bindAddresses.addAll(List.of(otherAddress, loopback));
            }

            @Override
            protected List<InetAddress> getInetAddresses(NetworkInterface iface) {
                return List.of(otherAddress, loopback);
            }
        };

        assertEquals(loopback, factory.getLocalAddress(networkInterface, false, InetAddress.getByName("127.0.0.2")));
        assertEquals(otherAddress,
                factory.getLocalAddress(networkInterface, false, InetAddress.getByName("198.51.100.1")));
    }
}
