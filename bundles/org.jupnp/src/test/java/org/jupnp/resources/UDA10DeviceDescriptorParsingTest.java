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
package org.jupnp.resources;

import static org.junit.jupiter.api.Assertions.*;

import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.jupnp.binding.xml.DescriptorBindingException;
import org.jupnp.binding.xml.DeviceDescriptorBinder;
import org.jupnp.binding.xml.UDA10DeviceDescriptorBinderImpl;
import org.jupnp.binding.xml.UDA10DeviceDescriptorBinderSAXImpl;
import org.jupnp.data.SampleData;
import org.jupnp.data.SampleDeviceRoot;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.profile.RemoteClientInfo;
import org.jupnp.util.io.IO;

class UDA10DeviceDescriptorParsingTest {

    // A DOCTYPE would let the parser load external DTDs and entities (XXE), no descriptor needs one
    private static final String DESCRIPTOR_WITH_DOCTYPE = "<?xml version=\"1.0\"?>"
            + "<!DOCTYPE root [<!ENTITY e \"Device\">]>" + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\">"
            + "<device><deviceType>urn:schemas-upnp-org:device:MY-DEVICE-TYPE:1</deviceType>"
            + "<friendlyName>My&e;</friendlyName><UDN>uuid:MY-DEVICE-123</UDN></device></root>";

    @Test
    void readUDA10DescriptorDOM() throws Exception {
        DeviceDescriptorBinder binder = new UDA10DeviceDescriptorBinderImpl();

        RemoteDevice device = new RemoteDevice(SampleData.createRemoteDeviceIdentity());
        device = binder.describe(device, IO.readLines(getClass().getResourceAsStream("/descriptors/device/uda10.xml")));

        SampleDeviceRoot.assertLocalResourcesMatch(
                new MockUpnpService().getConfiguration().getNamespace().getResources(device));
        SampleDeviceRoot.assertMatch(device, SampleData.createRemoteDevice());
    }

    @Test
    void readUDA10DescriptorSAX() throws Exception {
        DeviceDescriptorBinder binder = new UDA10DeviceDescriptorBinderSAXImpl();

        RemoteDevice device = new RemoteDevice(SampleData.createRemoteDeviceIdentity());
        device = binder.describe(device, IO.readLines(getClass().getResourceAsStream("/descriptors/device/uda10.xml")));

        SampleDeviceRoot.assertLocalResourcesMatch(
                new MockUpnpService().getConfiguration().getNamespace().getResources(device));
        SampleDeviceRoot.assertMatch(device, SampleData.createRemoteDevice());
    }

    @Test
    void rejectDescriptorWithDoctypeDOM() throws Exception {
        DeviceDescriptorBinder binder = new UDA10DeviceDescriptorBinderImpl();
        RemoteDevice device = new RemoteDevice(SampleData.createRemoteDeviceIdentity());
        assertThrows(DescriptorBindingException.class, () -> binder.describe(device, DESCRIPTOR_WITH_DOCTYPE));
    }

    @Test
    void rejectDescriptorWithDoctypeSAX() throws Exception {
        DeviceDescriptorBinder binder = new UDA10DeviceDescriptorBinderSAXImpl();
        RemoteDevice device = new RemoteDevice(SampleData.createRemoteDeviceIdentity());
        assertThrows(DescriptorBindingException.class, () -> binder.describe(device, DESCRIPTOR_WITH_DOCTYPE));
    }

    @Test
    void writeUDA10Descriptor() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        DeviceDescriptorBinder binder = new UDA10DeviceDescriptorBinderImpl();

        RemoteDevice device = SampleData.createRemoteDevice();
        String descriptorXml = binder.generate(device, new RemoteClientInfo(),
                upnpService.getConfiguration().getNamespace());

        RemoteDevice hydratedDevice = new RemoteDevice(SampleData.createRemoteDeviceIdentity());
        hydratedDevice = binder.describe(hydratedDevice, descriptorXml);

        SampleDeviceRoot
                .assertLocalResourcesMatch(upnpService.getConfiguration().getNamespace().getResources(hydratedDevice)

                );
        SampleDeviceRoot.assertMatch(hydratedDevice, device);
    }

    @Test
    void writeUDA10DescriptorWithProvider() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        DeviceDescriptorBinder binder = new UDA10DeviceDescriptorBinderImpl();

        LocalDevice device = SampleData.createLocalDevice(true);
        String descriptorXml = binder.generate(device, new RemoteClientInfo(),
                upnpService.getConfiguration().getNamespace());

        RemoteDevice hydratedDevice = new RemoteDevice(SampleData.createRemoteDeviceIdentity());
        hydratedDevice = binder.describe(hydratedDevice, descriptorXml);

        SampleDeviceRoot
                .assertLocalResourcesMatch(upnpService.getConfiguration().getNamespace().getResources(hydratedDevice)

                );
        // SampleDeviceRoot.assertMatch(hydratedDevice, device, false);
    }

    @Test
    void readUDA10DescriptorWithURLBase() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        DeviceDescriptorBinder binder = upnpService.getConfiguration().getDeviceDescriptorBinderUDA10();

        RemoteDevice device = new RemoteDevice(SampleData.createRemoteDeviceIdentity());
        device = binder.describe(device,
                IO.readLines(getClass().getResourceAsStream("/descriptors/device/uda10_withbase.xml")));

        assertEquals(SampleData.getLocalBaseURL() + "mfc.html",
                device.normalizeURI(device.getDetails().getManufacturerDetails().getManufacturerURI()).toString());
        assertEquals(SampleData.getLocalBaseURL() + "someotherbase/MY-DEVICE-123/model.html",
                device.normalizeURI(device.getDetails().getModelDetails().getModelURI()).toString());
        assertEquals("http://www.4thline.org/some_ui",
                device.normalizeURI(device.getDetails().getPresentationURI()).toString());

        assertEquals(SampleData.getLocalBaseURL() + "someotherbase/MY-DEVICE-123/icon.png",
                device.normalizeURI(device.getIcons()[0].getUri()).toString());

        assertEquals(SampleData.getLocalBaseURL() + "someotherbase/MY-DEVICE-123/svc/upnp-org/MY-SERVICE-123/desc.xml",
                device.normalizeURI(device.getServices()[0].getDescriptorURI()).toString());
        assertEquals(SampleData.getLocalBaseURL() + "someotherbase/MY-DEVICE-123/svc/upnp-org/MY-SERVICE-123/control",
                device.normalizeURI(device.getServices()[0].getControlURI()).toString());
        assertEquals(SampleData.getLocalBaseURL() + "someotherbase/MY-DEVICE-123/svc/upnp-org/MY-SERVICE-123/events",
                device.normalizeURI(device.getServices()[0].getEventSubscriptionURI()).toString());

        assertTrue(device.isRoot());
    }

    @Test
    void readUDA10DescriptorWithURLBase2() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        DeviceDescriptorBinder binder = upnpService.getConfiguration().getDeviceDescriptorBinderUDA10();

        RemoteDevice device = new RemoteDevice(SampleData.createRemoteDeviceIdentity());
        device = binder.describe(device,
                IO.readLines(getClass().getResourceAsStream("/descriptors/device/uda10_withbase2.xml")));

        assertEquals(SampleData.getLocalBaseURL() + "mfc.html",
                device.normalizeURI(device.getDetails().getManufacturerDetails().getManufacturerURI()).toString());

        assertEquals(SampleData.getLocalBaseURL() + "model.html",
                device.normalizeURI(device.getDetails().getModelDetails().getModelURI()).toString());
        assertEquals("http://www.4thline.org/some_ui",
                device.normalizeURI(device.getDetails().getPresentationURI()).toString());

        assertEquals(SampleData.getLocalBaseURL() + "icon.png",
                device.normalizeURI(device.getIcons()[0].getUri()).toString());

        assertEquals(SampleData.getLocalBaseURL() + "svc.xml",
                device.normalizeURI(device.getServices()[0].getDescriptorURI()).toString());
        assertEquals(SampleData.getLocalBaseURL() + "control",
                device.normalizeURI(device.getServices()[0].getControlURI()).toString());
        assertEquals(SampleData.getLocalBaseURL() + "events",
                device.normalizeURI(device.getServices()[0].getEventSubscriptionURI()).toString());

        assertTrue(device.isRoot());
    }

    static Stream<DeviceDescriptorBinder> getBinders() {
        return Stream.of(new UDA10DeviceDescriptorBinderImpl(), new UDA10DeviceDescriptorBinderSAXImpl());
    }

    @ParameterizedTest
    @MethodSource("getBinders")
    void readDescriptorWithMaximumNumberOfDLNACaps(DeviceDescriptorBinder binder) throws Exception {
        RemoteDevice device = readDescriptorWithDLNACaps(binder, 64);

        assertEquals(64, device.getDetails().getDlnaCaps().getCaps().length);
        assertEquals("cap-63", device.getDetails().getDlnaCaps().getCaps()[63]);
    }

    @ParameterizedTest
    @MethodSource("getBinders")
    void ignoreTooManyDLNACaps(DeviceDescriptorBinder binder) throws Exception {
        RemoteDevice device = readDescriptorWithDLNACaps(binder, 65);

        // Only the capabilities are left out
        assertNull(device.getDetails().getDlnaCaps());
        assertEquals("My Testdevice", device.getDetails().getFriendlyName());
        assertEquals(2, device.getDetails().getDlnaDocs().length);
        assertEquals(1, device.getEmbeddedDevices().length);
    }

    private RemoteDevice readDescriptorWithDLNACaps(DeviceDescriptorBinder binder, int entries) throws Exception {
        String descriptor = IO.readLines(getClass().getResourceAsStream("/descriptors/device/uda10.xml"));
        String caps = IntStream.range(0, entries).mapToObj(i -> "cap-" + i).collect(Collectors.joining(","));
        assertTrue(descriptor.contains(">av-upload,image-upload,audio-upload<"));
        return binder.describe(new RemoteDevice(SampleData.createRemoteDeviceIdentity()),
                descriptor.replace(">av-upload,image-upload,audio-upload<", ">" + caps + "<"));
    }

    @Test
    void readUDA10DescriptorWithEmptyURLBase() throws Exception {
        DeviceDescriptorBinder binder = new UDA10DeviceDescriptorBinderImpl();

        RemoteDevice device = new RemoteDevice(SampleData.createRemoteDeviceIdentity());
        device = binder.describe(device,
                IO.readLines(getClass().getResourceAsStream("/descriptors/device/uda10_emptybase.xml")));

        SampleDeviceRoot.assertLocalResourcesMatch(
                new MockUpnpService().getConfiguration().getNamespace().getResources(device));
        SampleDeviceRoot.assertMatch(device, SampleData.createRemoteDevice());
    }

    @Test
    void readUDA10DescriptorWithURLBaseOfOtherScheme() throws Exception {
        String descriptorXml = IO.readLines(getClass().getResourceAsStream("/descriptors/device/uda10_withbase.xml"));
        RemoteDevice device = new RemoteDevice(SampleData.createRemoteDeviceIdentity());

        for (DeviceDescriptorBinder binder : new DeviceDescriptorBinder[] { new UDA10DeviceDescriptorBinderImpl(),
                new UDA10DeviceDescriptorBinderSAXImpl() }) {
            assertNotNull(binder.describe(device, descriptorXml).getDetails().getBaseURL());
            for (String urlBase : new String[] { "file:///someotherbase/", "jar:file:/foo.jar!/", "x1:x" }) {
                assertThrows(DescriptorBindingException.class,
                        () -> binder.describe(device,
                                descriptorXml.replace("http://127.0.0.1:0/someotherbase/MY-DEVICE-123/", urlBase)),
                        urlBase);
            }
        }
    }
}
