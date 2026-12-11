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

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.ValidationException;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.types.UDN;
import org.jupnp.registry.DefaultRegistryListener;
import org.jupnp.registry.Registry;

/**
 * The services of a device must not declare more than 32768 actions, arguments, state variables and allowed values
 * together. Each service of these devices declares 4096, the most a single service may declare.
 */
class RetrieveRemoteDescriptorsItemLimitTest {

    private static final UDN DEVICE_UDN = new UDN("item-limit-test");

    private final AtomicReference<Exception> failure = new AtomicReference<>();

    @Test
    void deviceWithMaximumNumberOfServiceItemsIsRegistered() throws Exception {
        MockUpnpService upnpService = discover(8);

        assertEquals(
                List.of("/item-limit/device.xml", "/service0.xml", "/service1.xml", "/service2.xml", "/service3.xml",
                        "/service4.xml", "/service5.xml", "/service6.xml", "/service7.xml"),
                getRequestedPaths(upnpService));
        RemoteDevice device = upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, false);
        assertNotNull(device);
        assertEquals(8, device.getServices().length);
        assertNull(failure.get());
    }

    @Test
    void deviceWithTooManyServiceItemsIsRefusedWithoutRetrievingFurtherServices() throws Exception {
        MockUpnpService upnpService = discover(10);

        // The ninth service exceeds the limit, the descriptor of the tenth one is not retrieved anymore
        assertEquals(
                List.of("/item-limit/device.xml", "/service0.xml", "/service1.xml", "/service2.xml", "/service3.xml",
                        "/service4.xml", "/service5.xml", "/service6.xml", "/service7.xml", "/service8.xml"),
                getRequestedPaths(upnpService));
        assertNull(upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, false));
        assertInstanceOf(ValidationException.class, failure.get());
    }

    private MockUpnpService discover(int services) throws Exception {
        MockUpnpService upnpService = new MockUpnpService() {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public StreamResponseMessage getStreamResponseMessage(StreamRequestMessage request) {
                        String descriptor = "/item-limit/device.xml".equals(request.getUri().getPath())
                                ? createDeviceDescriptor(services)
                                : createServiceDescriptor(4095);
                        return new StreamResponseMessage(descriptor, ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8);
                    }
                };
            }
        };
        upnpService.startup();
        upnpService.getRegistry().addListener(new DefaultRegistryListener() {
            @Override
            public void remoteDeviceDiscoveryFailed(Registry registry, RemoteDevice device, Exception e) {
                failure.set(e);
            }
        });

        new RetrieveRemoteDescriptors(upnpService, new RemoteDevice(new RemoteDeviceIdentity(DEVICE_UDN, 1800,
                URI.create("http://127.0.0.1:8080/item-limit/device.xml").toURL(), null, null))).run();
        return upnpService;
    }

    private static List<String> getRequestedPaths(MockUpnpService upnpService) {
        return upnpService.getRouter().getSentStreamRequestMessages().stream()
                .map(request -> request.getUri().getPath()).collect(Collectors.toList());
    }

    private static String createDeviceDescriptor(int services) {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\"?>"
                + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><specVersion><major>1</major><minor>0</minor>"
                + "</specVersion><device><deviceType>urn:schemas-upnp-org:device:Test:1</deviceType>"
                + "<friendlyName>Test</friendlyName><manufacturer>Test</manufacturer><modelName>Test</modelName>"
                + "<UDN>" + DEVICE_UDN + "</UDN><serviceList>");
        for (int i = 0; i < services; i++) {
            xml.append("<service><serviceType>urn:schemas-upnp-org:service:Test").append(i)
                    .append(":1</serviceType><serviceId>urn:upnp-org:serviceId:Test").append(i)
                    .append("</serviceId><SCPDURL>/service").append(i).append(".xml</SCPDURL><controlURL>/control")
                    .append(i).append("</controlURL><eventSubURL>/event").append(i).append("</eventSubURL></service>");
        }
        return xml.append("</serviceList></device></root>").toString();
    }

    /**
     * @return A service descriptor with a state variable and its allowed values.
     */
    private static String createServiceDescriptor(int allowedValues) {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\"?>"
                + "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><specVersion><major>1</major><minor>0</minor>"
                + "</specVersion><serviceStateTable><stateVariable sendEvents=\"no\"><name>Variable</name>"
                + "<dataType>string</dataType><allowedValueList>");
        for (int i = 0; i < allowedValues; i++) {
            xml.append("<allowedValue>Value").append(i).append("</allowedValue>");
        }
        return xml.append("</allowedValueList></stateVariable></serviceStateTable></scpd>").toString();
    }
}
