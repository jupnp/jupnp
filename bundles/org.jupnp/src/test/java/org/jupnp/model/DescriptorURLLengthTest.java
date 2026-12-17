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

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.URL;

import org.junit.jupiter.api.Test;
import org.jupnp.binding.xml.DeviceDescriptorBinder;
import org.jupnp.binding.xml.UDA10DeviceDescriptorBinderImpl;
import org.jupnp.binding.xml.UDA10DeviceDescriptorBinderSAXImpl;
import org.jupnp.data.SampleData;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.Icon;
import org.jupnp.model.meta.ManufacturerDetails;
import org.jupnp.model.meta.ModelDetails;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDAServiceId;
import org.jupnp.model.types.UDAServiceType;

/**
 * The URLs of a remote device are resolved against each other whenever they are used, their length is limited.
 */
class DescriptorURLLengthTest {

    static final URI SHORT = URI.create("foo");
    static final URI LONGEST = URI.create("a".repeat(Constants.MAX_DESCRIPTOR_URL_LENGTH));
    static final URI OVERLONG = URI.create("a".repeat(Constants.MAX_DESCRIPTOR_URL_LENGTH + 1));

    @Test
    void serviceURLs() throws Exception {
        new RemoteService(new UDAServiceType("Foo"), new UDAServiceId("Foo"), LONGEST, LONGEST, LONGEST);

        assertThrows(ValidationException.class,
                () -> new RemoteService(new UDAServiceType("Foo"), new UDAServiceId("Foo"), OVERLONG, SHORT, SHORT));
        assertThrows(ValidationException.class,
                () -> new RemoteService(new UDAServiceType("Foo"), new UDAServiceId("Foo"), SHORT, OVERLONG, SHORT));
        assertThrows(ValidationException.class,
                () -> new RemoteService(new UDAServiceType("Foo"), new UDAServiceId("Foo"), SHORT, SHORT, OVERLONG));
    }

    @Test
    void baseURL() throws Exception {
        URL baseURL = new URL("http://127.0.0.1/");
        new RemoteDevice(SampleData.createRemoteDeviceIdentity(), new UDADeviceType("Foo", 1),
                createDeviceDetails(baseURL), new RemoteService[0]);

        URL overlongBaseURL = new URL(baseURL, OVERLONG.toString());
        assertThrows(ValidationException.class, () -> new RemoteDevice(SampleData.createRemoteDeviceIdentity(),
                new UDADeviceType("Foo", 1), createDeviceDetails(overlongBaseURL), new RemoteService[0]));
    }

    @Test
    void iconURLs() throws Exception {
        RemoteDevice rd = new RemoteDevice(SampleData.createRemoteDeviceIdentity(), new UDADeviceType("Foo", 1),
                new DeviceDetails("Foo"), new Icon[] { new Icon("image/png", 123, 123, 8, LONGEST),
                        new Icon("image/png", 123, 123, 8, OVERLONG) },
                new RemoteService[0]);
        assertEquals(1, rd.findIcons().length);
        assertEquals(LONGEST, rd.findIcons()[0].getUri());
    }

    @Test
    void descriptorWithOverlongURLBase() throws Exception {
        for (DeviceDescriptorBinder binder : new DeviceDescriptorBinder[] { new UDA10DeviceDescriptorBinderImpl(),
                new UDA10DeviceDescriptorBinderSAXImpl() }) {
            RemoteDevice device = binder.describe(new RemoteDevice(SampleData.createRemoteDeviceIdentity()),
                    createDescriptor("http://127.0.0.1/"));
            assertEquals(1, device.findServices().length);

            // Resolving a URL against this one would take java.net.URI quadratic time
            String overlongURLBase = "http://127.0.0.1/" + "a/".repeat(Constants.MAX_DESCRIPTOR_URL_LENGTH)
                    + "../".repeat(Constants.MAX_DESCRIPTOR_URL_LENGTH);
            assertThrows(ValidationException.class,
                    () -> binder.describe(new RemoteDevice(SampleData.createRemoteDeviceIdentity()),
                            createDescriptor(overlongURLBase)));
        }
    }

    static String createDescriptor(String urlBase) {
        // @formatter:off
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<root xmlns=\"urn:schemas-upnp-org:device-1-0\">\n" +
                "   <specVersion>\n" +
                "      <major>1</major>\n" +
                "      <minor>0</minor>\n" +
                "   </specVersion>\n" +
                "   <URLBase>" + urlBase + "</URLBase>\n" +
                "   <device>\n" +
                "      <deviceType>urn:schemas-upnp-org:device:BinaryLight:1</deviceType>\n" +
                "      <friendlyName>Foo</friendlyName>\n" +
                "      <manufacturer>Foo</manufacturer>\n" +
                "      <modelName>Foo</modelName>\n" +
                "      <UDN>uuid:872843be-9fb4-4eb4-8250-0b629c047a27</UDN>\n" +
                "      <serviceList>\n" +
                "         <service>\n" +
                "            <serviceType>urn:schemas-upnp-org:service:SwitchPower:1</serviceType>\n" +
                "            <serviceId>urn:upnp-org:serviceId:SwitchPower</serviceId>\n" +
                "            <SCPDURL>scpd.xml</SCPDURL>\n" +
                "            <controlURL>control</controlURL>\n" +
                "            <eventSubURL>event</eventSubURL>\n" +
                "         </service>\n" +
                "      </serviceList>\n" +
                "   </device>\n" +
                "</root>";
        // @formatter:on
    }

    static DeviceDetails createDeviceDetails(URL baseURL) {
        return new DeviceDetails(baseURL, "Foo", new ManufacturerDetails("Foo"), new ModelDetails("Foo"), null, null,
                null);
    }
}
