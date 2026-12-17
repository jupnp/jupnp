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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.jupnp.binding.staging.MutableDevice;
import org.jupnp.binding.xml.DescriptorBindingException;
import org.jupnp.binding.xml.DeviceDescriptorBinder;
import org.jupnp.binding.xml.RecoveringUDA10DeviceDescriptorBinderImpl;
import org.jupnp.binding.xml.UDA10DeviceDescriptorBinderImpl;
import org.jupnp.binding.xml.UDA10DeviceDescriptorBinderSAXImpl;
import org.jupnp.data.SampleData;
import org.jupnp.model.ValidationException;
import org.jupnp.model.meta.RemoteDevice;

/**
 * Embedded devices of a descriptor may be nested up to {@link MutableDevice#MAX_EMBEDDED_DEVICE_DEPTH} levels deep.
 */
class NestedDeviceListParsingTest {

    static Stream<DeviceDescriptorBinder> getBinders() {
        return Stream.of(new UDA10DeviceDescriptorBinderImpl(), new UDA10DeviceDescriptorBinderSAXImpl(),
                new RecoveringUDA10DeviceDescriptorBinderImpl());
    }

    @ParameterizedTest
    @MethodSource("getBinders")
    void readMaximumDepth(DeviceDescriptorBinder binder) throws Exception {
        RemoteDevice device = readDevice(binder, MutableDevice.MAX_EMBEDDED_DEVICE_DEPTH);
        assertEquals(MutableDevice.MAX_EMBEDDED_DEVICE_DEPTH, device.findEmbeddedDevices().length);
    }

    @ParameterizedTest
    @MethodSource("getBinders")
    void readFailureBeyondMaximumDepth(DeviceDescriptorBinder binder) {
        // The SAX binder reads the nesting without recursion, the graph is rejected when it is built
        Class<? extends Exception> expected = binder instanceof UDA10DeviceDescriptorBinderSAXImpl
                ? ValidationException.class
                : DescriptorBindingException.class;
        assertThrows(expected, () -> readDevice(binder, MutableDevice.MAX_EMBEDDED_DEVICE_DEPTH + 1));
    }

    @ParameterizedTest
    @MethodSource("getBinders")
    void readFailureVeryDeep(DeviceDescriptorBinder binder) {
        // Deep enough to overflow the stack if the binder followed the nesting. The XML parser may have a limit of
        // its own, so any exception will do as long as it is not a StackOverflowError
        assertThrows(Exception.class, () -> readDevice(binder, 20000));
    }

    protected RemoteDevice readDevice(DeviceDescriptorBinder binder, int depth) throws Exception {
        RemoteDevice device = new RemoteDevice(SampleData.createRemoteDeviceIdentity());
        return binder.describe(device, createDescriptor(depth));
    }

    /**
     * A root device with a chain of embedded devices, each one in the device list of the one before.
     */
    protected String createDescriptor(int depth) {
        StringBuilder xml = new StringBuilder("<root xmlns=\"urn:schemas-upnp-org:device-1-0\">");
        for (int level = 0; level <= depth; level++) {
            xml.append("<device><deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>");
            xml.append("<friendlyName>Level ").append(level).append("</friendlyName>");
            xml.append("<UDN>uuid:level-").append(level).append("</UDN>");
            xml.append(level < depth ? "<deviceList>" : "</device>");
        }
        for (int level = 0; level < depth; level++) {
            xml.append("</deviceList></device>");
        }
        return xml.append("</root>").toString();
    }
}
