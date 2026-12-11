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

import java.time.Duration;
import java.util.Locale;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.jupnp.binding.xml.RecoveringUDA10DeviceDescriptorBinderImpl;
import org.jupnp.binding.xml.RecoveringUDA10ServiceDescriptorBinderImpl;
import org.jupnp.binding.xml.RecoveringUDA10ServiceDescriptorBinderSAXImpl;
import org.jupnp.binding.xml.ServiceDescriptorBinder;
import org.jupnp.binding.xml.UDA10ServiceDescriptorBinderImpl;
import org.jupnp.binding.xml.UDA10ServiceDescriptorBinderSAXImpl;
import org.jupnp.data.SampleData;
import org.jupnp.model.ModelUtil;
import org.jupnp.model.meta.ActionArgument;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.types.BooleanDatatype;
import org.jupnp.model.types.CustomDatatype;
import org.jupnp.model.types.Datatype;
import org.jupnp.model.types.InvalidValueException;

/**
 * Text of a remote descriptor (or message) that is compared with our names without regard to case can have any
 * length. It must not be converted to upper or lower case for that: <code>String.toUpperCase()</code> and
 * <code>String.toLowerCase()</code> need quadratic time for characters with a longer upper or lower case form.
 */
class DescriptorTextCaseConversionTest {

    // The lower case form of U+0130 and the upper case form of U+00DF are two characters long
    private static final String LONGER_IN_LOWER_CASE = "\u0130".repeat(200_000);
    private static final String LONGER_IN_UPPER_CASE = "\u00df".repeat(200_000);

    static Stream<ServiceDescriptorBinder> getBinders() {
        return Stream.of(new UDA10ServiceDescriptorBinderImpl(), new UDA10ServiceDescriptorBinderSAXImpl(),
                new RecoveringUDA10ServiceDescriptorBinderImpl(), new RecoveringUDA10ServiceDescriptorBinderSAXImpl());
    }

    @ParameterizedTest
    @MethodSource("getBinders")
    void readMixedCaseServiceDescriptor(ServiceDescriptorBinder binder) throws Exception {
        RemoteService service = binder.describe(SampleData.createUndescribedRemoteService(),
                createDescriptor("Variable1", "BooLean", "Yes", "Out"));
        assertEquals(Datatype.Builtin.BOOLEAN,
                service.getStateVariable("Variable0").getTypeDetails().getDatatype().getBuiltin());
        assertTrue(service.getStateVariable("Variable0").getEventDetails().isSendEvents());
        assertEquals(ActionArgument.Direction.OUT, service.getAction("Action0").getArguments()[0].getDirection());

        service = binder.describe(SampleData.createUndescribedRemoteService(),
                createDescriptor("Variable1", "BOOLEAN", "nO", "In"));
        assertFalse(service.getStateVariable("Variable0").getEventDetails().isSendEvents());
        assertEquals(ActionArgument.Direction.IN, service.getAction("Action0").getArguments()[0].getDirection());
    }

    @ParameterizedTest
    @MethodSource("getBinders")
    void readLongServiceDescriptorTextQuickly(ServiceDescriptorBinder binder) {
        RemoteService service = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> binder.describe(SampleData.createUndescribedRemoteService(), createDescriptor(
                        LONGER_IN_LOWER_CASE, LONGER_IN_LOWER_CASE, LONGER_IN_UPPER_CASE, LONGER_IN_UPPER_CASE)));
        // An unknown data type, and the values that are assumed for anything else than "yes" and "out"
        assertInstanceOf(CustomDatatype.class, service.getStateVariable("Variable0").getTypeDetails().getDatatype());
        assertFalse(service.getStateVariable("Variable0").getEventDetails().isSendEvents());
        assertEquals(ActionArgument.Direction.IN, service.getAction("Action0").getArguments()[0].getDirection());
        assertNotNull(service.getStateVariable(LONGER_IN_LOWER_CASE));
        assertTimeoutPreemptively(Duration.ofSeconds(5), service::validate);
    }

    @Test
    void readLongManufacturerQuickly() {
        String descriptor = "<?xml version=\"1.0\"?><root xmlns=\"urn:schemas-upnp-org:device-1-0\">"
                + "<specVersion><major>1</major><minor>0</minor></specVersion><device>"
                + "<deviceType>urn:schemas-upnp-org:device:BinaryLight:1</deviceType>"
                + "<friendlyName>Light</friendlyName><manufacturer>" + LONGER_IN_LOWER_CASE + "</manufacturer>"
                + "<modelName>Light</modelName><UDN>uuid:11111111-2222-3333-4444-555555555555</UDN>"
                + "</device></root>";
        RemoteDevice device = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> new RecoveringUDA10DeviceDescriptorBinderImpl()
                        .describe(new RemoteDevice(SampleData.createRemoteDeviceIdentity()), descriptor));
        assertEquals(LONGER_IN_LOWER_CASE, device.getDetails().getManufacturerDetails().getManufacturer());
    }

    @Test
    void lookUpDatatypeByLongNameQuickly() {
        assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> assertNull(Datatype.Builtin.getByDescriptorName(LONGER_IN_LOWER_CASE)));
        for (Datatype.Builtin builtin : Datatype.Builtin.values()) {
            assertNotNull(Datatype.Builtin.getByDescriptorName(builtin.getDescriptorName()));
            assertNotNull(Datatype.Builtin.getByDescriptorName(builtin.getDescriptorName().toUpperCase(Locale.ROOT)));
            assertNull(Datatype.Builtin.getByDescriptorName(builtin.getDescriptorName() + "x"));
        }
    }

    @Test
    void parseLongBooleanValueQuickly() {
        BooleanDatatype datatype = new BooleanDatatype();
        assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> assertThrows(InvalidValueException.class, () -> datatype.valueOf(LONGER_IN_UPPER_CASE)));
        assertTrue(datatype.valueOf("Yes"));
        assertTrue(datatype.valueOf("tRUE"));
        assertFalse(datatype.valueOf("No"));
        assertFalse(datatype.valueOf("fALSE"));
        assertThrows(InvalidValueException.class, () -> datatype.valueOf("yess"));
    }

    @Test
    void validateLongNameQuickly() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> ModelUtil.isValidUDAName(LONGER_IN_LOWER_CASE));
        assertTrue(ModelUtil.isValidUDAName("xmName"));
        assertFalse(ModelUtil.isValidUDAName("xmlName"));
        assertFalse(ModelUtil.isValidUDAName("XmLName"));
        assertFalse(ModelUtil.isValidUDAName("xml"));
    }

    private static String createDescriptor(String variableName, String dataType, String sendEvents, String direction) {
        return "<?xml version=\"1.0\"?><scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">"
                + "<specVersion><major>1</major><minor>0</minor></specVersion>"
                + "<actionList><action><name>Action0</name><argumentList><argument><name>Argument0</name>"
                + "<direction>" + direction + "</direction><relatedStateVariable>Variable0</relatedStateVariable>"
                + "</argument></argumentList></action></actionList>" + "<serviceStateTable><stateVariable sendEvents=\""
                + sendEvents + "\"><name>Variable0</name><dataType>" + dataType + "</dataType></stateVariable>"
                + "<stateVariable sendEvents=\"no\"><name>" + variableName + "</name><dataType>string</dataType>"
                + "</stateVariable></serviceStateTable></scpd>";
    }
}
