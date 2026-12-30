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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jupnp.binding.xml.DescriptorBindingException;
import org.jupnp.binding.xml.DeviceDescriptorBinder;
import org.jupnp.binding.xml.ServiceDescriptorBinder;
import org.jupnp.binding.xml.UDA10DeviceDescriptorBinderImpl;
import org.jupnp.binding.xml.UDA10ServiceDescriptorBinderImpl;
import org.jupnp.binding.xml.UDA10ServiceDescriptorBinderSAXImpl;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.ValidationException;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.meta.Device;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.Service;
import org.jupnp.model.types.UDN;
import org.jupnp.registry.DefaultRegistryListener;
import org.jupnp.registry.Registry;

/**
 * A remote device chooses the content of its descriptors. Whatever fails while they are processed must not leave the
 * task of the executor, but is reported to the registry listeners.
 */
class RetrieveRemoteDescriptorsUncheckedExceptionTest {

    private static final UDN DEVICE_UDN = new UDN("light");
    private static final String VALID_VARIABLE = "<stateVariable><name>Status</name><dataType>boolean</dataType>"
            + "</stateVariable>";

    private final List<Exception> failures = new ArrayList<>();
    private boolean registered;
    private DeviceDescriptorBinder deviceBinder = new UDA10DeviceDescriptorBinderImpl();
    private ServiceDescriptorBinder serviceBinder = new UDA10ServiceDescriptorBinderImpl();

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void stateVariableWithAllowedValuesButWithoutDatatype(boolean saxBinder) throws Exception {
        retrieve("/device.xml", "/service.xml",
                "<stateVariable><name>Status</name>"
                        + "<allowedValueList><allowedValue>On</allowedValue></allowedValueList></stateVariable>",
                saxBinder);
        assertEquals(1, failures.size());
        assertInstanceOf(ValidationException.class, failures.get(0));
        assertFalse(registered);
    }

    @Test
    void serviceDescriptorUrlWhichIsNoUri() throws Exception {
        retrieve("/device.xml", "http://#", VALID_VARIABLE, false);
        assertEquals(1, failures.size());
        assertInstanceOf(DescriptorBindingException.class, failures.get(0));
        // Like with any other service that can't be described
        assertTrue(registered);
    }

    @Test
    void uncheckedExceptionWhileServiceDescriptorIsRetrieved() throws Exception {
        retrieve("/device.xml", "/throw.xml", VALID_VARIABLE, false);
        assertEquals(1, failures.size());
        assertInstanceOf(IllegalStateException.class, failures.get(0));
    }

    @Test
    void uncheckedExceptionWhileDeviceDescriptorIsRetrieved() throws Exception {
        retrieve("/throw.xml", "/service.xml", VALID_VARIABLE, false);
        assertFalse(registered);
    }

    /**
     * A parser that calls itself for every nested element, as the DOM parser of Android does.
     */
    @Test
    void stackOverflowWhileDeviceDescriptorIsParsed() throws Exception {
        deviceBinder = new UDA10DeviceDescriptorBinderImpl() {
            @Override
            public <D extends Device> D describe(D undescribedDevice, String descriptorXml)
                    throws DescriptorBindingException, ValidationException {
                return describe(undescribedDevice, descriptorXml);
            }
        };
        retrieve("/device.xml", "/service.xml", VALID_VARIABLE, false);
        assertFalse(registered);
    }

    @Test
    void stackOverflowWhileServiceDescriptorIsParsed() throws Exception {
        serviceBinder = new UDA10ServiceDescriptorBinderImpl() {
            @Override
            public <S extends Service> S describe(S undescribedService, String descriptorXml)
                    throws DescriptorBindingException, ValidationException {
                return describe(undescribedService, descriptorXml);
            }
        };
        retrieve("/device.xml", "/service.xml", VALID_VARIABLE, false);
        assertEquals(1, failures.size());
        assertInstanceOf(StackOverflowError.class, failures.get(0).getCause());
    }

    @Test
    void validDescriptors() throws Exception {
        retrieve("/device.xml", "/service.xml", VALID_VARIABLE, false);
        assertEquals(List.of(), failures);
        assertTrue(registered);
    }

    private void retrieve(String devicePath, String serviceUrl, String stateVariable, boolean saxBinder)
            throws Exception {
        MockUpnpService upnpService = new MockUpnpService(new MockUpnpServiceConfiguration() {
            @Override
            public DeviceDescriptorBinder getDeviceDescriptorBinderUDA10() {
                return deviceBinder;
            }

            @Override
            public ServiceDescriptorBinder getServiceDescriptorBinderUDA10() {
                return saxBinder ? new UDA10ServiceDescriptorBinderSAXImpl() : serviceBinder;
            }
        }) {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public StreamResponseMessage getStreamResponseMessage(StreamRequestMessage request) {
                        String path = request.getUri().getPath();
                        if ("/throw.xml".equals(path)) {
                            throw new IllegalStateException("Unexpected failure");
                        }
                        String descriptor = "/device.xml".equals(path) ? createDeviceDescriptor(serviceUrl)
                                : "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><serviceStateTable>" + stateVariable
                                        + "</serviceStateTable></scpd>";
                        return new StreamResponseMessage(descriptor, ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8);
                    }
                };
            }
        };
        upnpService.startup();
        upnpService.getRegistry().addListener(new DefaultRegistryListener() {
            @Override
            public void remoteDeviceDiscoveryFailed(Registry registry, RemoteDevice device, Exception e) {
                failures.add(e);
            }
        });

        RemoteDevice device = new RemoteDevice(new RemoteDeviceIdentity(DEVICE_UDN, 1800,
                URI.create("http://127.0.0.1:8080" + devicePath).toURL(), null, null));
        assertDoesNotThrow(() -> new RetrieveRemoteDescriptors(upnpService, device).run());
        registered = upnpService.getRegistry().getRemoteDevice(DEVICE_UDN, true) != null;

        upnpService.shutdown();
    }

    private static String createDeviceDescriptor(String serviceUrl) {
        return "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><specVersion><major>1</major><minor>0</minor>"
                + "</specVersion><device><deviceType>urn:schemas-upnp-org:device:BinaryLight:1</deviceType>"
                + "<friendlyName>Light</friendlyName><manufacturer>Test</manufacturer><modelName>Test</modelName>"
                + "<UDN>" + DEVICE_UDN + "</UDN><serviceList><service>"
                + "<serviceType>urn:schemas-upnp-org:service:SwitchPower:1</serviceType>"
                + "<serviceId>urn:upnp-org:serviceId:SwitchPower</serviceId><SCPDURL>" + serviceUrl
                + "</SCPDURL><controlURL>/control</controlURL><eventSubURL>/event</eventSubURL></service></serviceList>"
                + "</device></root>";
    }
}
