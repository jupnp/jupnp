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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.Constants;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.types.UDN;

/**
 * The services which a retry takes over from the registered device, instead of retrieving their descriptors again,
 * count for the limits of the device graph, and the device which the retry registers takes the place of the
 * registered one.
 */
class RetrieveRemoteDescriptorsRetryLimitTest {

    private static final UDN DEVICE_UDN = new UDN("retry-limit-test");
    private static final String DEVICE_PATH = "/retry-limit/device.xml";
    private static final int SERVICES = 10;

    // Service descriptors which the device does not deliver
    private final Set<String> failingPaths = new HashSet<>(Set.of("/service8.xml", "/service9.xml"));
    private final List<String> serviceDescriptors = new ArrayList<>();
    private final String deviceDescriptor = createDeviceDescriptor(SERVICES);

    private Integer registryMaxCount;

    @Test
    void retryDescribesTheRemainingServices() throws Exception {
        serviceDescriptors.addAll(createLargeServiceDescriptors(8,
                Constants.MAX_DESCRIPTOR_GRAPH_BYTES - deviceDescriptor.length() - 1000));
        serviceDescriptors.add(createServiceDescriptor(0));
        serviceDescriptors.add(createServiceDescriptor(0));
        MockUpnpService upnpService = createUpnpService();

        describe(upnpService, false);
        assertEquals(8, upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, true).getServices().length);

        upnpService.getRouter().getSentStreamRequestMessages().clear();
        failingPaths.clear();
        describe(upnpService, true);

        // The descriptors of the services described before are not retrieved again
        assertEquals(List.of(DEVICE_PATH, "/service8.xml", "/service9.xml"), getRequestedPaths(upnpService));
        assertEquals(SERVICES, upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, true).getServices().length);
    }

    @Test
    void servicesTakenOverFromTheRegisteredDeviceCountForTheSizeLimit() throws Exception {
        serviceDescriptors.addAll(createLargeServiceDescriptors(8,
                Constants.MAX_DESCRIPTOR_GRAPH_BYTES - deviceDescriptor.length() - 1000));
        serviceDescriptors.add(createServiceDescriptor(2000));
        serviceDescriptors.add(createServiceDescriptor(0));
        MockUpnpService upnpService = createUpnpService();

        describe(upnpService, false);
        assertEquals(8, upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, true).getServices().length);

        upnpService.getRouter().getSentStreamRequestMessages().clear();
        failingPaths.clear();
        describe(upnpService, true);

        // Together with the eight services of the registered device, the ninth exceeds the limit of the device graph
        assertEquals(List.of(DEVICE_PATH, "/service8.xml"), getRequestedPaths(upnpService));
        assertEquals(8, upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, true).getServices().length);
    }

    @Test
    void retryReplacesTheRegisteredDeviceWhenTheRegistryHoldsAsManyDevicesAsItMay() throws Exception {
        for (int i = 0; i < SERVICES; i++) {
            serviceDescriptors.add(createServiceDescriptor(0));
        }
        registryMaxCount = 1;
        MockUpnpService upnpService = createUpnpService();

        describe(upnpService, false);
        assertEquals(8, upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, true).getServices().length);

        failingPaths.clear();
        describe(upnpService, true);

        assertEquals(1, upnpService.getRegistry().getRemoteDevices().size());
        assertEquals(SERVICES, upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, true).getServices().length);
    }

    private MockUpnpService createUpnpService() {
        MockUpnpService upnpService = new MockUpnpService(new MockUpnpServiceConfiguration() {
            @Override
            public int getRemoteDeviceMaxCount() {
                return registryMaxCount != null ? registryMaxCount : super.getRemoteDeviceMaxCount();
            }
        }) {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public StreamResponseMessage getStreamResponseMessage(StreamRequestMessage request) {
                        String path = request.getUri().getPath();
                        if (failingPaths.contains(path)) {
                            return new StreamResponseMessage(UpnpResponse.Status.NOT_FOUND);
                        }
                        String descriptor = DEVICE_PATH.equals(path) ? deviceDescriptor
                                : serviceDescriptors.get(Integer.parseInt(path.replaceAll("\\D", "")));
                        return new StreamResponseMessage(descriptor, ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8);
                    }
                };
            }
        };
        upnpService.startup();
        return upnpService;
    }

    /**
     * @param retry Whether the retry of the registered device is due.
     */
    private static void describe(MockUpnpService upnpService, boolean retry) throws Exception {
        new RetrieveRemoteDescriptors(upnpService, new RemoteDevice(new RemoteDeviceIdentity(DEVICE_UDN, 1800,
                URI.create("http://127.0.0.1:8080" + DEVICE_PATH).toURL(), null, null))) {
            @Override
            protected long nanoTime() {
                return System.nanoTime() + (retry ? TimeUnit.HOURS.toNanos(1) : 0);
            }
        }.run();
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
     * @return Service descriptors which are as large as the given size together, none of them larger than
     *         {@link Constants#MAX_DESCRIPTOR_BYTES}.
     */
    private static List<String> createLargeServiceDescriptors(int count, int size) {
        List<String> descriptors = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            descriptors
                    .add(createServiceDescriptor(i < count - 1 ? size / count : size - (count - 1) * (size / count)));
        }
        return descriptors;
    }

    /**
     * @return A service descriptor with a state variable, padded to the given size if it is larger.
     */
    private static String createServiceDescriptor(int size) {
        String descriptor = "<?xml version=\"1.0\"?><scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><specVersion>"
                + "<major>1</major><minor>0</minor></specVersion><serviceStateTable><stateVariable sendEvents=\"no\">"
                + "<name>Variable</name><dataType>string</dataType></stateVariable></serviceStateTable></scpd>";
        int padding = size - descriptor.length() - "<!---->".length();
        return padding < 0 ? descriptor : descriptor + "<!--" + "x".repeat(padding) + "-->";
    }
}
