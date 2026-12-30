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
package org.jupnp.transport.impl;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.control.ActionSampleData;
import org.jupnp.data.SampleData;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.action.ActionInvocation;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.control.IncomingActionResponseMessage;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.message.header.EventSequenceHeader;
import org.jupnp.model.message.header.NTEventHeader;
import org.jupnp.model.message.header.NTSHeader;
import org.jupnp.model.message.header.SoapActionHeader;
import org.jupnp.model.message.header.SubscriptionIdHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.Action;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.types.NotificationSubtype;
import org.jupnp.model.types.SoapActionType;
import org.jupnp.protocol.ReceivingSync;
import org.jupnp.transport.spi.GENAEventProcessor;
import org.jupnp.transport.spi.SOAPActionProcessor;
import org.xml.sax.SAXParseException;

/**
 * A parser can call itself for every nested element, as the DOM parser of Android does. A body for which it runs out
 * of stack is an invalid one, the error must not leave the thread that processes the message.
 */
class UnprocessableBodyTest {

    // The parser calls the error handler for it, whose failure is indistinguishable from one of the parser itself
    private static final String BODY = "<unclosed";

    private MockUpnpService upnpService;

    @BeforeEach
    void startUp() {
        upnpService = new MockUpnpService(new MockUpnpServiceConfiguration() {
            @Override
            public SOAPActionProcessor getSoapActionProcessor() {
                return new OverflowingActionProcessor();
            }

            @Override
            public GENAEventProcessor getGenaEventProcessor() {
                return new OverflowingEventProcessor();
            }
        });
        upnpService.startup();
    }

    @AfterEach
    void shutDown() {
        upnpService.shutdown();
    }

    @Test
    void actionRequest() throws Exception {
        LocalDevice device = ActionSampleData.createTestDevice();
        upnpService.getRegistry().addDevice(device);
        LocalService<?> service = device.getServices()[0];

        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.POST,
                upnpService.getConfiguration().getNamespace().getControlPath(service));
        request.getHeaders().add(UpnpHeader.Type.CONTENT_TYPE,
                new ContentTypeHeader(ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8));
        request.getHeaders().add(UpnpHeader.Type.SOAPACTION,
                new SoapActionHeader(new SoapActionType(service.getServiceType(), "GetTarget")));

        assertInternalServerError(request);
    }

    @Test
    void event() throws Exception {
        RemoteDevice device = SampleData.createRemoteDevice();
        upnpService.getRegistry().addDevice(device);

        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.NOTIFY,
                upnpService.getConfiguration().getNamespace().getEventCallbackPath(device.findServices()[0]));
        request.getHeaders().add(UpnpHeader.Type.CONTENT_TYPE,
                new ContentTypeHeader(ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8));
        request.getHeaders().add(UpnpHeader.Type.NT, new NTEventHeader());
        request.getHeaders().add(UpnpHeader.Type.NTS, new NTSHeader(NotificationSubtype.PROPCHANGE));
        request.getHeaders().add(UpnpHeader.Type.SID, new SubscriptionIdHeader("uuid:unknown"));
        request.getHeaders().add(UpnpHeader.Type.SEQ, new EventSequenceHeader(0));

        assertInternalServerError(request);
    }

    @Test
    void actionResponse() throws Exception {
        Action<?> action = ActionSampleData.createTestDevice().getServices()[0].getAction("GetTarget");
        IncomingActionResponseMessage response = new IncomingActionResponseMessage(new StreamResponseMessage(BODY));

        UnsupportedDataException e = assertThrows(UnsupportedDataException.class,
                () -> new OverflowingActionProcessor().readBody(response, new ActionInvocation<>(action)));

        // The stack trace is as deep as the document
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            assertFalse(cause instanceof Error);
        }
    }

    private void assertInternalServerError(StreamRequestMessage request) throws Exception {
        request.setBody(BODY);
        ReceivingSync<?, ?> protocol = upnpService.getProtocolFactory().createReceivingSync(request);

        assertDoesNotThrow(protocol::run);

        assertEquals(UpnpResponse.Status.INTERNAL_SERVER_ERROR.getStatusCode(),
                protocol.getOutputMessage().getOperation().getStatusCode());
    }

    private static class OverflowingActionProcessor extends SOAPActionProcessorImpl {

        @Override
        public void fatalError(SAXParseException e) {
            fatalError(e);
        }
    }

    private static class OverflowingEventProcessor extends GENAEventProcessorImpl {

        @Override
        public void fatalError(SAXParseException e) {
            fatalError(e);
        }
    }
}
