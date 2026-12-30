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
package org.jupnp.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.types.UDN;

/**
 * Descriptors are only requested from the IP address of the device. Its descriptor must not direct requests to other
 * hosts, and no host name chosen by a device is looked up.
 */
class RetrieveRemoteDescriptorsHostTest {

    private static final String LOCATION = "http://192.168.1.20:8080/device.xml";

    @ParameterizedTest
    @ValueSource(strings = { "/service.xml", "http://192.168.1.20:8081/service.xml" })
    void serviceDescriptorIsRequestedFromAddressOfDevice(String serviceUrl) throws Exception {
        assertEquals(List.of(LOCATION, URI.create(LOCATION).resolve(serviceUrl).toString()),
                retrieve(LOCATION, "", serviceUrl));
    }

    @ParameterizedTest
    @ValueSource(strings = { "http://192.168.1.21:8080/service.xml", "http://127.0.0.1:8080/service.xml",
            "http://localhost:8080/service.xml", "http://device.invalid:8080/service.xml",
            "//device.invalid/service.xml" })
    void serviceDescriptorIsNotRequestedFromOtherHost(String serviceUrl) throws Exception {
        assertEquals(List.of(LOCATION), retrieve(LOCATION, "", serviceUrl));
    }

    @Test
    void serviceDescriptorIsNotRequestedFromOtherBaseUrl() throws Exception {
        assertEquals(List.of(LOCATION),
                retrieve(LOCATION, "<URLBase>http://device.invalid:8080/</URLBase>", "/service.xml"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "http://device.invalid:8080/device.xml", "http://[fe80::1%25zone]:8080/device.xml" })
    void deviceDescriptorIsNotRequestedFromHostName(String location) throws Exception {
        assertEquals(List.of(), retrieve(location, "", "/service.xml"));
    }

    private static List<String> retrieve(String location, String urlBase, String serviceUrl) throws Exception {
        MockUpnpService upnpService = new MockUpnpService() {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public StreamResponseMessage getStreamResponseMessage(StreamRequestMessage request) {
                        return new StreamResponseMessage(
                                request.getUri().getPath().equals("/device.xml")
                                        ? createDeviceDescriptor(urlBase, serviceUrl)
                                        : "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"/>",
                                ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8);
                    }
                };
            }
        };
        upnpService.startup();
        try {
            RemoteDevice device = new RemoteDevice(
                    new RemoteDeviceIdentity(new UDN("light"), 1800, URI.create(location).toURL(), null, null));
            new RetrieveRemoteDescriptors(upnpService, device).run();

            List<String> requested = new ArrayList<>();
            for (StreamRequestMessage request : upnpService.getRouter().getSentStreamRequestMessages()) {
                requested.add(request.getUri().toString());
            }
            return requested;
        } finally {
            upnpService.shutdown();
        }
    }

    private static String createDeviceDescriptor(String urlBase, String serviceUrl) {
        return "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><specVersion><major>1</major><minor>0</minor>"
                + "</specVersion>" + urlBase + "<device><deviceType>urn:schemas-upnp-org:device:BinaryLight:1"
                + "</deviceType><friendlyName>Light</friendlyName><manufacturer>Test</manufacturer>"
                + "<modelName>Test</modelName><UDN>uuid:light</UDN><serviceList><service>"
                + "<serviceType>urn:schemas-upnp-org:service:SwitchPower:1</serviceType>"
                + "<serviceId>urn:upnp-org:serviceId:SwitchPower</serviceId><SCPDURL>" + serviceUrl
                + "</SCPDURL><controlURL>/control</controlURL><eventSubURL>/event</eventSubURL></service></serviceList>"
                + "</device></root>";
    }
}
