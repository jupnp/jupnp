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
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.jupnp.binding.xml.DescriptorBindingException;
import org.jupnp.binding.xml.ServiceDescriptorBinder;
import org.jupnp.binding.xml.UDA10ServiceDescriptorBinderImpl;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.Constants;
import org.jupnp.model.ValidationException;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.Service;
import org.jupnp.model.types.UDN;
import org.jupnp.registry.DefaultRegistryListener;
import org.jupnp.registry.RegistrationException;
import org.jupnp.registry.Registry;

/**
 * A descriptor must not be larger than 512 KiB, the device descriptor and the service descriptors of a device not
 * larger than 4 MiB together, and the descriptors of all registered devices not larger than the configured size.
 */
class RetrieveRemoteDescriptorsSizeLimitTest {

    private static final UDN DEVICE_UDN = new UDN("size-limit-test");
    private static final String DEVICE_PATH = "/size-limit/device.xml";

    private final AtomicReference<Exception> failure = new AtomicReference<>();
    private final AtomicInteger parsedServiceDescriptors = new AtomicInteger();

    // The limits of the registry, those of the default configuration if not set
    private Long registryMaxSize;
    private Integer registryMaxCount;

    @Test
    void serviceDescriptorOfMaximumSizeIsParsed() throws Exception {
        MockUpnpService upnpService = discover(createDeviceDescriptor(1),
                List.of(createServiceDescriptor(Constants.MAX_DESCRIPTOR_BYTES)));

        assertEquals(1, parsedServiceDescriptors.get());
        assertNotNull(upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, false));
        assertNull(failure.get());
    }

    @Test
    void largerServiceDescriptorIsRefusedWithoutBeingParsed() throws Exception {
        MockUpnpService upnpService = discover(createDeviceDescriptor(2),
                List.of(createServiceDescriptor(Constants.MAX_DESCRIPTOR_BYTES + 1), createServiceDescriptor(0)));

        assertEquals(getPaths(1), getRequestedPaths(upnpService));
        assertEquals(0, parsedServiceDescriptors.get());
        assertNull(upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, false));
        assertInstanceOf(ValidationException.class, failure.get());
    }

    @Test
    void largerDeviceDescriptorIsRefusedWithoutBeingParsed() throws Exception {
        MockUpnpService upnpService = discover(pad(createDeviceDescriptor(1), Constants.MAX_DESCRIPTOR_BYTES + 1),
                List.of(createServiceDescriptor(0)));

        // Its service descriptor would be retrieved next if it had been parsed
        assertEquals(getPaths(0), getRequestedPaths(upnpService));
        assertNull(upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, false));
    }

    @Test
    void deviceWithDescriptorsOfMaximumSizeIsRegistered() throws Exception {
        String deviceDescriptor = createDeviceDescriptor(8);
        List<String> serviceDescriptors = createLargeServiceDescriptors(8,
                Constants.MAX_DESCRIPTOR_GRAPH_BYTES - deviceDescriptor.length());

        MockUpnpService upnpService = discover(deviceDescriptor, serviceDescriptors);

        assertEquals(getPaths(8), getRequestedPaths(upnpService));
        RemoteDevice device = upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, false);
        assertNotNull(device);
        assertEquals(8, device.getServices().length);
        assertNull(failure.get());
    }

    @Test
    void deviceWithLargerDescriptorsIsRefusedWithoutRetrievingFurtherServices() throws Exception {
        String deviceDescriptor = createDeviceDescriptor(10);
        List<String> serviceDescriptors = new ArrayList<>(
                createLargeServiceDescriptors(8, Constants.MAX_DESCRIPTOR_GRAPH_BYTES - deviceDescriptor.length()));
        serviceDescriptors.add(createServiceDescriptor(0));
        serviceDescriptors.add(createServiceDescriptor(0));

        MockUpnpService upnpService = discover(deviceDescriptor, serviceDescriptors);

        // The ninth service descriptor exceeds the limit, it is not parsed and the tenth one is not retrieved anymore
        assertEquals(getPaths(9), getRequestedPaths(upnpService));
        assertEquals(8, parsedServiceDescriptors.get());
        assertNull(upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, false));
        assertInstanceOf(ValidationException.class, failure.get());
    }

    @Test
    void deviceFittingIntoTheRegistryLimitIsRegistered() throws Exception {
        String deviceDescriptor = createDeviceDescriptor(1);
        registryMaxSize = deviceDescriptor.length() + 10000L;

        MockUpnpService upnpService = discover(deviceDescriptor, List.of(createServiceDescriptor(10000)));

        assertNotNull(upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, false));
        assertNull(failure.get());
    }

    @Test
    void deviceExceedingTheRegistryLimitIsRefused() throws Exception {
        String deviceDescriptor = createDeviceDescriptor(1);
        registryMaxSize = deviceDescriptor.length() + 9999L;

        MockUpnpService upnpService = discover(deviceDescriptor, List.of(createServiceDescriptor(10000)));

        assertNull(upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, false));
        assertInstanceOf(RegistrationException.class, failure.get());
    }

    @Test
    void deviceIsRefusedTheSameWayWhenTheRegistryHoldsAsManyDevicesAsItMay() throws Exception {
        registryMaxCount = 0;

        MockUpnpService upnpService = discover(createDeviceDescriptor(1), List.of(createServiceDescriptor(10000)));

        assertNull(upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, false));
        assertInstanceOf(RegistrationException.class, failure.get());
    }

    private MockUpnpService discover(String deviceDescriptor, List<String> serviceDescriptors) throws Exception {
        ServiceDescriptorBinder serviceDescriptorBinder = new UDA10ServiceDescriptorBinderImpl() {
            @Override
            public <S extends Service> S describe(S undescribedService, String descriptorXml)
                    throws DescriptorBindingException, ValidationException {
                parsedServiceDescriptors.incrementAndGet();
                return super.describe(undescribedService, descriptorXml);
            }
        };
        MockUpnpService upnpService = new MockUpnpService(new MockUpnpServiceConfiguration() {
            @Override
            public ServiceDescriptorBinder getServiceDescriptorBinderUDA10() {
                return serviceDescriptorBinder;
            }

            @Override
            public long getRemoteDescriptorsMaxSize() {
                return registryMaxSize != null ? registryMaxSize : super.getRemoteDescriptorsMaxSize();
            }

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
                        String descriptor = DEVICE_PATH.equals(path) ? deviceDescriptor
                                : serviceDescriptors.get(Integer.parseInt(path.replaceAll("\\D", "")));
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
                URI.create("http://127.0.0.1:8080" + DEVICE_PATH).toURL(), null, null))).run();
        return upnpService;
    }

    /**
     * @return The paths of the device descriptor and of the given number of service descriptors.
     */
    private static List<String> getPaths(int services) {
        List<String> paths = new ArrayList<>(List.of(DEVICE_PATH));
        for (int i = 0; i < services; i++) {
            paths.add("/service" + i + ".xml");
        }
        return paths;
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
        return pad("<?xml version=\"1.0\"?><scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><specVersion>"
                + "<major>1</major><minor>0</minor></specVersion><serviceStateTable><stateVariable sendEvents=\"no\">"
                + "<name>Variable</name><dataType>string</dataType></stateVariable></serviceStateTable></scpd>", size);
    }

    /**
     * @return The descriptor padded with a comment to the given size, if it is larger.
     */
    private static String pad(String descriptor, int size) {
        int padding = size - descriptor.length() - "<!---->".length();
        return padding < 0 ? descriptor : descriptor + "<!--" + "x".repeat(padding) + "-->";
    }
}
