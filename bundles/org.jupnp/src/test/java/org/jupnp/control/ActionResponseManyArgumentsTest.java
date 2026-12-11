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
package org.jupnp.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.action.ActionException;
import org.jupnp.model.action.ActionInvocation;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.control.IncomingActionResponseMessage;
import org.jupnp.model.meta.Action;
import org.jupnp.model.meta.ActionArgument;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.meta.StateVariable;
import org.jupnp.model.meta.StateVariableTypeDetails;
import org.jupnp.model.types.Datatype;
import org.jupnp.model.types.ErrorCode;
import org.jupnp.model.types.UDAServiceId;
import org.jupnp.model.types.UDAServiceType;
import org.jupnp.transport.impl.SOAPActionProcessorImpl;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * The output arguments of a remote action (its SCPD) and the elements of its response are both chosen by the remote
 * device: reading the response must not take time proportional to their product.
 */
class ActionResponseManyArgumentsTest {

    static final int B_ARGUMENTS = 18000;
    static final int A_ELEMENTS = 470000;

    static final String RESPONSE_START = "<?xml version=\"1.0\"?>"
            + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body>"
            + "<u:SetTargetResponse xmlns:u=\"urn:schemas-upnp-org:service:SwitchPower:1\">";
    static final String RESPONSE_END = "</u:SetTargetResponse></s:Body></s:Envelope>";

    @Test
    void readResponseWithManyOutputArgumentsAndRepeatedElements() throws Exception {
        ActionArgument[] outputs = new ActionArgument[B_ARGUMENTS + 1];
        StringBuilder elements = new StringBuilder("<a/>".repeat(A_ELEMENTS));
        for (int i = 0; i < B_ARGUMENTS; i++) {
            outputs[i] = new ActionArgument("b" + i, "A", ActionArgument.Direction.OUT);
            elements.append("<b").append(i).append("/>");
        }
        outputs[B_ARGUMENTS] = new ActionArgument("a", "A", ActionArgument.Direction.OUT);

        ActionInvocation invocation = new ActionInvocation(createAction(outputs));
        IncomingActionResponseMessage message = createResponse(elements.toString());

        assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> new SOAPActionProcessorImpl().readBody(message, invocation));
        assertEquals(B_ARGUMENTS + 1, invocation.getOutput().length);
    }

    @Test
    void readResponseUsesFirstElementOfNameOrAlias() throws Exception {
        ActionArgument[] outputs = {
                new ActionArgument("First", new String[] { "First1" }, "A", ActionArgument.Direction.OUT),
                new ActionArgument("Second", new String[] { "Second1" }, "A", ActionArgument.Direction.OUT),
                new ActionArgument("Third", "A", ActionArgument.Direction.OUT) };

        ActionInvocation invocation = new ActionInvocation(createAction(outputs));
        new SOAPActionProcessorImpl().readBody(createResponse("<Third>third</Third><u:Second1>alias</u:Second1>"
                + "<Unknown>ignored</Unknown><Second>name</Second><First>name</First><First1>alias</First1>"
                + "<Third>repeated</Third>"), invocation);

        assertEquals("name", invocation.getOutput("First").getValue());
        assertEquals("alias", invocation.getOutput("Second").getValue());
        assertEquals("third", invocation.getOutput("Third").getValue());
    }

    @Test
    void readResponseWithRepeatedElementInsteadOfArgument() throws Exception {
        ActionArgument[] outputs = { new ActionArgument("First", "A", ActionArgument.Direction.OUT),
                new ActionArgument("Second", "A", ActionArgument.Direction.OUT) };

        ActionInvocation invocation = new ActionInvocation(createAction(outputs));
        IncomingActionResponseMessage message = createResponse("<First>one</First><First>two</First>");

        UnsupportedDataException e = assertThrows(UnsupportedDataException.class,
                () -> new SOAPActionProcessorImpl().readBody(message, invocation));
        ActionException cause = assertInstanceOf(ActionException.class, e.getCause());
        assertEquals(ErrorCode.ARGUMENT_VALUE_INVALID.getCode(), cause.getErrorCode());
    }

    @Test
    void responseKeepsCustomArgumentNodeLookup() throws Exception {
        ActionArgument[] outputs = { new ActionArgument("Result", "A", ActionArgument.Direction.OUT) };
        ActionInvocation invocation = new ActionInvocation(createAction(outputs));
        AtomicBoolean lookupCalled = new AtomicBoolean();
        SOAPActionProcessorImpl processor = new SOAPActionProcessorImpl() {
            @Override
            protected Node findActionArgumentNode(List<Node> nodes, ActionArgument arg) {
                lookupCalled.set(true);
                return super.findActionArgumentNode(nodes, arg);
            }
        };

        processor.readBody(createResponse("<Result>value</Result>"), invocation);

        assertTrue(lookupCalled.get());
        assertEquals("value", invocation.getOutput("Result").getValue());
    }

    @Test
    void responseKeepsInheritedCustomArgumentNodeLookup() throws Exception {
        ActionArgument[] outputs = { new ActionArgument("Result", "A", ActionArgument.Direction.OUT) };
        ActionInvocation invocation = new ActionInvocation(createAction(outputs));
        // The lookup is customized by a superclass of the processor, the processor class itself does not declare it
        CustomLookupProcessor processor = new CustomLookupProcessor() {
        };

        processor.readBody(createResponse("<Other>other</Other><Result>value</Result>"), invocation);

        assertEquals(1, processor.lookups.get());
        assertEquals("other", invocation.getOutput("Result").getValue());
    }

    @Test
    void responseOfSubclassWithoutCustomLookupIsIndexed() throws Exception {
        int arguments = 200;
        ActionArgument[] outputs = new ActionArgument[arguments];
        StringBuilder elements = new StringBuilder();
        for (int i = 0; i < arguments; i++) {
            outputs[i] = new ActionArgument("b" + i, "A", ActionArgument.Direction.OUT);
            elements.append("<b").append(i).append("/>");
        }
        ActionInvocation invocation = new ActionInvocation(createAction(outputs));
        AtomicInteger nameReads = new AtomicInteger();
        SOAPActionProcessorImpl processor = new SOAPActionProcessorImpl() {
            @Override
            protected String getUnprefixedNodeName(Node node) {
                nameReads.incrementAndGet();
                return super.getUnprefixedNodeName(node);
            }
        };

        processor.readBody(createResponse(elements.toString()), invocation);

        assertEquals(arguments, invocation.getOutput().length);
        // Scanning the elements for every argument reads about arguments * arguments / 2 names
        assertTrue(nameReads.get() <= 3 * arguments, "Element names read: " + nameReads.get());
    }

    @Test
    void responseArgumentsMustResolveToDistinctNodes() throws Exception {
        ActionArgument[] outputs = { new ActionArgument("First", "A", ActionArgument.Direction.OUT),
                new ActionArgument("Second", new String[] { "First" }, "A", ActionArgument.Direction.OUT) };
        ActionInvocation invocation = new ActionInvocation(createAction(outputs));

        UnsupportedDataException error = assertThrows(UnsupportedDataException.class,
                () -> new SOAPActionProcessorImpl().readBody(createResponse("<First>one</First><Second>two</Second>"),
                        invocation));

        ActionException cause = assertInstanceOf(ActionException.class, error.getCause());
        assertEquals(ErrorCode.ARGUMENT_VALUE_INVALID.getCode(), cause.getErrorCode());
    }

    /**
     * Resolves every argument to the first element of the response, whatever its name.
     */
    static class CustomLookupProcessor extends SOAPActionProcessorImpl {

        final AtomicInteger lookups = new AtomicInteger();

        @Override
        protected List<Node> getMatchingNodes(NodeList nodeList, ActionArgument[] args) {
            List<Node> nodes = new ArrayList<>();
            for (int i = 0; i < nodeList.getLength(); i++) {
                nodes.add(nodeList.item(i));
            }
            return nodes;
        }

        @Override
        protected Node findActionArgumentNode(List<Node> nodes, ActionArgument arg) {
            lookups.incrementAndGet();
            return nodes.get(0);
        }
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    static Action createAction(ActionArgument[] outputs) throws Exception {
        RemoteService service = new RemoteService(new UDAServiceType("SwitchPower"), new UDAServiceId("SwitchPower"),
                URI.create("/scpd.xml"), URI.create("/control"), URI.create("/event"),
                new Action[] { new Action("SetTarget", outputs) }, new StateVariable[] {
                        new StateVariable("A", new StateVariableTypeDetails(Datatype.Builtin.STRING.getDatatype())) });
        return service.getAction("SetTarget");
    }

    static IncomingActionResponseMessage createResponse(String elements) {
        return new IncomingActionResponseMessage(new StreamResponseMessage(RESPONSE_START + elements + RESPONSE_END));
    }
}
