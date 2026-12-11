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

import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.jupnp.binding.xml.DescriptorBindingException;
import org.jupnp.binding.xml.RecoveringUDA10ServiceDescriptorBinderImpl;
import org.jupnp.binding.xml.RecoveringUDA10ServiceDescriptorBinderSAXImpl;
import org.jupnp.binding.xml.ServiceDescriptorBinder;
import org.jupnp.binding.xml.UDA10ServiceDescriptorBinderImpl;
import org.jupnp.binding.xml.UDA10ServiceDescriptorBinderSAXImpl;
import org.jupnp.data.SampleData;
import org.jupnp.data.SampleServiceOne;
import org.jupnp.model.ValidationException;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.util.io.IO;

class UDA10ServiceDescriptorParsingTest {

    // A DOCTYPE would let the parser load external DTDs and entities (XXE), no descriptor needs one
    private static final String DESCRIPTOR_WITH_DOCTYPE = "<?xml version=\"1.0\"?>"
            + "<!DOCTYPE scpd [<!ENTITY e \"Status\">]>" + "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">"
            + "<actionList><action><name>Get&e;</name></action></actionList>"
            + "<serviceStateTable><stateVariable sendEvents=\"no\"><name>Status</name>"
            + "<dataType>boolean</dataType></stateVariable></serviceStateTable></scpd>";

    @Test
    void readUDA10DescriptorDOM() throws Exception {
        ServiceDescriptorBinder binder = new UDA10ServiceDescriptorBinderImpl();
        RemoteService service = SampleData.createUndescribedRemoteService();
        service = binder.describe(service,
                IO.readLines(getClass().getResourceAsStream("/descriptors/service/uda10.xml")));
        SampleServiceOne.assertMatch(service, SampleData.getFirstService(SampleData.createRemoteDevice()));
    }

    @Test
    void readUDA10DescriptorSAX() throws Exception {
        ServiceDescriptorBinder binder = new UDA10ServiceDescriptorBinderSAXImpl();
        RemoteService service = SampleData.createUndescribedRemoteService();
        service = binder.describe(service,
                IO.readLines(getClass().getResourceAsStream("/descriptors/service/uda10.xml")));
        SampleServiceOne.assertMatch(service, SampleData.getFirstService(SampleData.createRemoteDevice()));
    }

    @Test
    void rejectDescriptorWithDoctypeDOM() {
        ServiceDescriptorBinder binder = new UDA10ServiceDescriptorBinderImpl();
        assertThrows(DescriptorBindingException.class,
                () -> binder.describe(SampleData.createUndescribedRemoteService(), DESCRIPTOR_WITH_DOCTYPE));
    }

    @Test
    void rejectDescriptorWithDoctypeSAX() {
        ServiceDescriptorBinder binder = new UDA10ServiceDescriptorBinderSAXImpl();
        assertThrows(DescriptorBindingException.class,
                () -> binder.describe(SampleData.createUndescribedRemoteService(), DESCRIPTOR_WITH_DOCTYPE));
    }

    @Test
    void writeUDA10Descriptor() throws Exception {
        ServiceDescriptorBinder binder = new UDA10ServiceDescriptorBinderImpl();
        RemoteDevice rd = SampleData.createRemoteDevice();
        String descriptorXml = binder.generate(SampleData.getFirstService(rd));

        RemoteService service = SampleData.createUndescribedRemoteService();
        service = binder.describe(service, descriptorXml);
        SampleServiceOne.assertMatch(service, SampleData.getFirstService(rd));
    }

    static Stream<ServiceDescriptorBinder> getBinders() {
        return Stream.of(new UDA10ServiceDescriptorBinderImpl(), new UDA10ServiceDescriptorBinderSAXImpl(),
                new RecoveringUDA10ServiceDescriptorBinderImpl(), new RecoveringUDA10ServiceDescriptorBinderSAXImpl());
    }

    @ParameterizedTest
    @MethodSource("getBinders")
    void readDescriptorWithMaximumNumberOfItems(ServiceDescriptorBinder binder) throws Exception {
        // 16 actions, 240 arguments, 240 state variables and 3600 allowed values
        RemoteService service = binder.describe(SampleData.createUndescribedRemoteService(),
                createDescriptor(16, 15, 240, 3600));

        assertEquals(16, service.getActions().length);
        assertEquals(15, service.getAction("Action0").getArguments().length);
        assertEquals(240, service.getStateVariables().length);
        assertEquals(3600, service.getStateVariable("Variable0").getTypeDetails().getAllowedValues().length);
    }

    @ParameterizedTest
    @MethodSource("getBinders")
    void refuseDescriptorWithTooManyItems(ServiceDescriptorBinder binder) {
        String descriptor = createDescriptor(16, 15, 240, 3601);
        assertThrows(ValidationException.class,
                () -> binder.describe(SampleData.createUndescribedRemoteService(), descriptor));
    }

    /**
     * @return A service descriptor with actions which have the same number of arguments each, and string state
     *         variables of which the first one has the allowed values.
     */
    private static String createDescriptor(int actions, int argumentsPerAction, int stateVariables, int allowedValues) {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\"?>"
                + "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><specVersion><major>1</major><minor>0</minor>"
                + "</specVersion><actionList>");
        for (int i = 0; i < actions; i++) {
            xml.append("<action><name>Action").append(i).append("</name><argumentList>");
            for (int j = 0; j < argumentsPerAction; j++) {
                xml.append("<argument><name>Argument").append(j).append("</name><direction>in</direction>"
                        + "<relatedStateVariable>Variable0</relatedStateVariable></argument>");
            }
            xml.append("</argumentList></action>");
        }
        xml.append("</actionList><serviceStateTable>");
        for (int i = 0; i < stateVariables; i++) {
            xml.append("<stateVariable sendEvents=\"no\"><name>Variable").append(i)
                    .append("</name><dataType>string</dataType>");
            if (i == 0) {
                xml.append("<allowedValueList>");
                for (int j = 0; j < allowedValues; j++) {
                    xml.append("<allowedValue>Value").append(j).append("</allowedValue>");
                }
                xml.append("</allowedValueList>");
            }
            xml.append("</stateVariable>");
        }
        return xml.append("</serviceStateTable></scpd>").toString();
    }
}
