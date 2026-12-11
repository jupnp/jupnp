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
package org.jupnp.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.URL;

import org.junit.jupiter.api.Test;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDN;

/**
 * Service URLs of a remote device have to be on the IP address its descriptor was retrieved from.
 */
class RemoteDeviceTest {

    private static final String LOCATION_NOT_AN_IP_ADDRESS = "only accepted when the device descriptor location"
            + " uses an IP address";
    private static final String NOT_ON_THE_IP_ADDRESS = "not on the IP address of the device descriptor";

    /**
     * Each connection to a host name resolves it again, and may end up on another address than the descriptor was
     * retrieved from, e.g. a loopback address.
     */
    @Test
    void serviceURLsAreRefusedWhenTheDescriptorLocationUsesAHostName() throws Exception {
        RemoteDevice device = device("http://device.example:49152/description.xml", null);
        assertRefused(device, "/control", LOCATION_NOT_AN_IP_ADDRESS);
        assertRefused(device, "control", LOCATION_NOT_AN_IP_ADDRESS);
        assertRefused(device, "http://device.example:49152/control", LOCATION_NOT_AN_IP_ADDRESS);

        assertRefused(device("http://localhost:49152/description.xml", null), "/control", LOCATION_NOT_AN_IP_ADDRESS);
        assertRefused(device("http://device.example:49152/description.xml", "http://192.168.1.10:49152/"), "/control",
                LOCATION_NOT_AN_IP_ADDRESS);
    }

    @Test
    void serviceURLsAreAcceptedOnTheIPv4AddressOfTheDescriptorLocation() throws Exception {
        RemoteDevice device = device("http://192.168.1.10:49152/description.xml", null);
        assertAccepted(device, "/control", "http://192.168.1.10:49152/control");
        assertAccepted(device, "control", "http://192.168.1.10:49152/control");
        // The port is not compared
        assertAccepted(device, "http://192.168.1.10:8080/control", "http://192.168.1.10:8080/control");

        assertAccepted(device("http://192.168.1.10:49152/description.xml", "http://192.168.1.10:8080/base/"), "control",
                "http://192.168.1.10:8080/base/control");
    }

    @Test
    void serviceURLsOnAnotherHostAreRefused() throws Exception {
        RemoteDevice device = device("http://192.168.1.10:49152/description.xml", null);
        assertRefused(device, "http://127.0.0.1:49152/control", NOT_ON_THE_IP_ADDRESS);
        assertRefused(device, "http://192.168.1.11:49152/control", NOT_ON_THE_IP_ADDRESS);
        assertRefused(device, "http://[::1]:49152/control", NOT_ON_THE_IP_ADDRESS);
        assertRefused(device, "http://device.example:49152/control", NOT_ON_THE_IP_ADDRESS);

        assertRefused(device("http://192.168.1.10:49152/description.xml", "http://127.0.0.1:49152/"), "/control",
                NOT_ON_THE_IP_ADDRESS);
        assertRefused(device("http://192.168.1.10:49152/description.xml", "http://device.example:49152/"), "/control",
                NOT_ON_THE_IP_ADDRESS);
    }

    /**
     * The addresses are compared, not their spelling.
     */
    @Test
    void compressedAndExpandedIPv6AddressesMatch() throws Exception {
        RemoteDevice device = device("http://[2001:db8::10]:49152/description.xml", null);
        assertAccepted(device, "/control", "http://[2001:db8::10]:49152/control");
        assertAccepted(device, "http://[2001:DB8:0:0:0:0:0:10]:49152/control",
                "http://[2001:DB8:0:0:0:0:0:10]:49152/control");
        assertAccepted(device, "http://[2001:0db8:0000:0000:0000:0000:0000:0010]:8080/control",
                "http://[2001:0db8:0000:0000:0000:0000:0000:0010]:8080/control");
        assertRefused(device, "http://[2001:db8::11]:49152/control", NOT_ON_THE_IP_ADDRESS);

        assertAccepted(device("http://[2001:DB8:0:0:0:0:0:10]:49152/description.xml", "http://[2001:db8::10]:8080/"),
                "/control", "http://[2001:db8::10]:8080/control");
    }

    /**
     * A zone ID names a network interface of this host, the device can't know it.
     */
    @Test
    void ipv6AddressesWithZoneIDAreRefused() throws Exception {
        assertRefused(device("http://[fe80::1%25eth0]:49152/description.xml", null), "/control",
                LOCATION_NOT_AN_IP_ADDRESS);
        assertRefused(device("http://[fe80::1]:49152/description.xml", null), "http://[fe80::1%25eth0]:49152/control",
                NOT_ON_THE_IP_ADDRESS);
    }

    /**
     * Only an IPv4 address in dotted-quad notation is an IP address, other notations are resolved differently by
     * different platforms.
     */
    @Test
    void otherIPv4NotationsAreRefused() throws Exception {
        assertRefused(device("http://127.1:49152/description.xml", null), "/control", LOCATION_NOT_AN_IP_ADDRESS);
        assertRefused(device("http://2130706433:49152/description.xml", null), "/control", LOCATION_NOT_AN_IP_ADDRESS);
        assertRefused(device("http://192.168.001.010:49152/description.xml", null), "/control",
                LOCATION_NOT_AN_IP_ADDRESS);
        assertRefused(device("http://192.168.1.8:49152/description.xml", null), "http://192.168.1.010:49152/control",
                NOT_ON_THE_IP_ADDRESS);
    }

    private static RemoteDevice device(String location, String urlBase) throws Exception {
        RemoteDeviceIdentity identity = new RemoteDeviceIdentity(new UDN("RemoteDeviceTest"), 1800, new URL(location),
                null, null);
        DeviceDetails details = new DeviceDetails(urlBase != null ? new URL(urlBase) : null, "Test Device", null, null,
                null, null, null);
        return new RemoteDevice(identity, new UDADeviceType("TestDevice"), details, new RemoteService[0]);
    }

    private static void assertAccepted(RemoteDevice device, String serviceURI, String expectedURL) {
        assertEquals(expectedURL, device.normalizeServiceURI(URI.create(serviceURI)).toString());
    }

    private static void assertRefused(RemoteDevice device, String serviceURI, String expectedReason) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> device.normalizeServiceURI(URI.create(serviceURI)));
        assertTrue(e.getMessage().contains(expectedReason), e.getMessage());
    }
}
