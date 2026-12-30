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

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

import org.junit.jupiter.api.Test;
import org.jupnp.UpnpService;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.action.ActionException;
import org.jupnp.model.action.ActionInvocation;
import org.jupnp.model.message.Connection;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.control.IncomingActionResponseMessage;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.message.header.EXTHeader;
import org.jupnp.model.message.header.ServerHeader;
import org.jupnp.model.message.header.SoapActionHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.message.header.UserAgentHeader;
import org.jupnp.model.meta.Action;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;
import org.jupnp.model.meta.QueryStateVariableAction;
import org.jupnp.model.meta.Service;
import org.jupnp.model.meta.StateVariableTypeDetails;
import org.jupnp.model.types.Datatype;
import org.jupnp.model.types.ErrorCode;
import org.jupnp.model.types.SoapActionType;
import org.jupnp.protocol.sync.ReceivingAction;
import org.jupnp.util.MimeType;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * @author Christian Bauer
 */
class ActionInvokeIncomingTest {

    public static final String SET_REQUEST = "<?xml version=\"1.0\"?>\n" + " <s:Envelope\n"
            + "     xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"\n"
            + "     s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">\n" + "   <s:Body>\n"
            + "     <u:SetTarget xmlns:u=\"urn:schemas-upnp-org:service:SwitchPower:1\">\n"
            + "       <NewTargetValue>1</NewTargetValue>\n" + "     </u:SetTarget>\n" + "   </s:Body>\n"
            + " </s:Envelope>";

    public static final String GET_REQUEST = "<?xml version=\"1.0\"?>\n" + " <s:Envelope\n"
            + "     xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"\n"
            + "     s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">\n" + "   <s:Body>\n"
            + "     <u:GetTarget xmlns:u=\"urn:schemas-upnp-org:service:SwitchPower:1\"/>\n" + "   </s:Body>\n"
            + " </s:Envelope>";

    public static final String QUERY_STATE_VARIABLE_REQUEST = "<?xml version=\"1.0\"?>\n" + " <s:Envelope\n"
            + "     xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"\n"
            + "     s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">\n" + "   <s:Body>\n"
            + "     <u:QueryStateVariable xmlns:u=\"urn:schemas-upnp-org:control-1-0\">\n"
            + "       <varName>Status</varName>\n" + "     </u:QueryStateVariable>\n" + "   </s:Body>\n"
            + " </s:Envelope>";

    @Test
    void incomingRemoteCallGet() throws Exception {
        incomingRemoteCallGet(ActionSampleData.createTestDevice());
    }

    @Test
    void incomingRemoteCallClientInfo() throws Exception {
        UpnpMessage<UpnpResponse> response = incomingRemoteCallGet(
                ActionSampleData.createTestDevice(ActionSampleData.LocalTestServiceWithClientInfo.class));

        assertEquals(4, response.getHeaders().size());
        assertEquals("foobar", response.getHeaders().getFirstHeader("X-MY-HEADER"));
    }

    public IncomingActionResponseMessage incomingRemoteCallGet(LocalDevice ld) {

        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        LocalService service = ld.getServices()[0];
        upnpService.getRegistry().addDevice(ld);

        Action action = service.getAction("GetTarget");

        URI controlURI = upnpService.getConfiguration().getNamespace().getControlPath(service);
        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.POST, controlURI);
        request.setConnection(new Connection() {
            @Override
            public boolean isOpen() {
                return true;
            }

            @Override
            public InetAddress getRemoteAddress() {
                try {
                    return InetAddress.getByName("10.0.0.1");
                } catch (UnknownHostException e) {
                    throw new RuntimeException(e);
                }
            }

            @Override
            public InetAddress getLocalAddress() {
                try {
                    return InetAddress.getByName("10.0.0.2");
                } catch (UnknownHostException e) {
                    throw new RuntimeException(e);
                }
            }
        });
        addMandatoryRequestHeaders(service, action, request);
        request.setBody(UpnpMessage.BodyType.STRING, GET_REQUEST);

        ReceivingAction prot = new ReceivingAction(upnpService, request);

        prot.run();

        StreamResponseMessage response = prot.getOutputMessage();

        assertNotNull(response);
        assertFalse(response.getOperation().isFailed());
        assertTrue(response.getHeaders().getFirstHeader(UpnpHeader.Type.CONTENT_TYPE, ContentTypeHeader.class)
                .isUDACompliantXML());
        assertNotNull(response.getHeaders().getFirstHeader(UpnpHeader.Type.EXT, EXTHeader.class));
        assertEquals(new ServerHeader().getValue(),
                response.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER, ServerHeader.class).getValue());

        IncomingActionResponseMessage responseMessage = new IncomingActionResponseMessage(response);
        ActionInvocation responseInvocation = new ActionInvocation(action);
        upnpService.getConfiguration().getSoapActionProcessor().readBody(responseMessage, responseInvocation);

        assertNotNull(responseInvocation.getOutput("RetTargetValue"));
        return responseMessage;
    }

    @Test
    void incomingRemoteCallGetConcurrent() throws Exception {

        // Register local device and its service
        MockUpnpService upnpService = new MockUpnpService(false, false, true);
        upnpService.startup();
        LocalDevice ld = ActionSampleData.createTestDevice(ActionSampleData.LocalTestServiceThrowsException.class);
        LocalService service = ld.getServices()[0];
        upnpService.getRegistry().addDevice(ld);

        // TODO: Use a latch instead of waiting
        int i = 0;
        while (i < 10) {
            new Thread(new ConcurrentGetTest(upnpService, service)).start();
            i++;
        }

        // Wait for the threads to finish
        Thread.sleep(2000);
    }

    static class ConcurrentGetTest implements Runnable {
        private final UpnpService upnpService;
        private final LocalService service;

        ConcurrentGetTest(UpnpService upnpService, LocalService service) {
            this.upnpService = upnpService;
            this.service = service;
        }

        @Override
        public void run() {
            Action action = service.getAction("GetTarget");

            URI controlURI = upnpService.getConfiguration().getNamespace().getControlPath(service);
            StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.POST, controlURI);
            request.getHeaders().add(UpnpHeader.Type.CONTENT_TYPE,
                    new ContentTypeHeader(ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8));

            SoapActionType actionType = new SoapActionType(service.getServiceType(), action.getName());
            request.getHeaders().add(UpnpHeader.Type.SOAPACTION, new SoapActionHeader(actionType));
            request.setBody(UpnpMessage.BodyType.STRING, GET_REQUEST);

            ReceivingAction prot = new ReceivingAction(upnpService, request);

            prot.run();

            StreamResponseMessage response = prot.getOutputMessage();

            assertNotNull(response);
            assertFalse(response.getOperation().isFailed());
            assertTrue(response.getHeaders().getFirstHeader(UpnpHeader.Type.CONTENT_TYPE, ContentTypeHeader.class)
                    .isUDACompliantXML());
            assertNotNull(response.getHeaders().getFirstHeader(UpnpHeader.Type.EXT, EXTHeader.class));
            assertEquals(new ServerHeader().getValue(),
                    response.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER, ServerHeader.class).getValue());

            IncomingActionResponseMessage responseMessage = new IncomingActionResponseMessage(response);
            ActionInvocation responseInvocation = new ActionInvocation(action);
            upnpService.getConfiguration().getSoapActionProcessor().readBody(responseMessage, responseInvocation);

            assertNotNull(responseInvocation.getOutput("RetTargetValue"));
        }
    }

    @Test
    void incomingRemoteCallSet() throws Exception {
        // Register local device and its service
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        LocalDevice ld = ActionSampleData.createTestDevice();
        LocalService service = ld.getServices()[0];
        upnpService.getRegistry().addDevice(ld);

        Action action = service.getAction("SetTarget");

        URI controlURI = upnpService.getConfiguration().getNamespace().getControlPath(service);
        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.POST, controlURI);
        addMandatoryRequestHeaders(service, action, request);
        request.setBody(UpnpMessage.BodyType.STRING, SET_REQUEST);

        ReceivingAction prot = new ReceivingAction(upnpService, request);

        prot.run();

        StreamResponseMessage response = prot.getOutputMessage();

        assertNotNull(response);
        assertFalse(response.getOperation().isFailed());
        assertTrue(response.getHeaders().getFirstHeader(UpnpHeader.Type.CONTENT_TYPE, ContentTypeHeader.class)
                .isUDACompliantXML());
        assertNotNull(response.getHeaders().getFirstHeader(UpnpHeader.Type.EXT, EXTHeader.class));
        assertEquals(new ServerHeader().getValue(),
                response.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER, ServerHeader.class).getValue());

        IncomingActionResponseMessage responseMessage = new IncomingActionResponseMessage(response);
        ActionInvocation responseInvocation = new ActionInvocation(action);
        upnpService.getConfiguration().getSoapActionProcessor().readBody(responseMessage, responseInvocation);

        assertEquals(0, responseInvocation.getOutput().length);
    }

    @Test
    void incomingRemoteCallArgumentValueOutOfRange() throws Exception {
        ActionException ex = incomingRemoteCallRestricted("SetLoadLevelTarget", "NewLoadLevelTarget", "250", 0);
        assertNotNull(ex);
        assertEquals(ErrorCode.ARGUMENT_VALUE_OUT_OF_RANGE.getCode(), ex.getErrorCode());

        ex = incomingRemoteCallRestricted("SetLoadLevelTarget", "NewLoadLevelTarget", "-7", 0);
        assertNotNull(ex);
        assertEquals(ErrorCode.ARGUMENT_VALUE_OUT_OF_RANGE.getCode(), ex.getErrorCode());

        assertNull(incomingRemoteCallRestricted("SetLoadLevelTarget", "NewLoadLevelTarget", "100", 100));
    }

    @Test
    void incomingRemoteCallArgumentValueNotInAllowedValues() throws Exception {
        ActionException ex = incomingRemoteCallRestricted("SetMode", "NewMode", "Dangerous", "Normal");
        assertNotNull(ex);
        assertEquals(ErrorCode.ARGUMENT_VALUE_OUT_OF_RANGE.getCode(), ex.getErrorCode());

        ex = incomingRemoteCallRestricted("SetMode", "NewMode", "", "Normal");
        assertNotNull(ex);
        assertEquals(ErrorCode.ARGUMENT_VALUE_OUT_OF_RANGE.getCode(), ex.getErrorCode());
    }

    @Test
    void incomingRemoteCallAcceptsTextAndCdataForAllowedValue() throws Exception {
        assertNull(incomingRemoteCallRestricted("SetMode", "NewMode", "Inverted", "Inverted"));
        assertNull(incomingRemoteCallRestricted("SetMode", "NewMode", "<![CDATA[Inverted]]>", "Inverted"));
        assertNull(incomingRemoteCallRestricted("SetMode", "NewMode", "In<![CDATA[vert]]>ed", "Inverted"));
    }

    @Test
    void keepsEmptyStringAllowedWhenListed() {
        StateVariableTypeDetails details = new StateVariableTypeDetails(Datatype.Builtin.STRING.getDatatype(), null,
                new String[] { "", "Normal" }, null);

        assertTrue(details.isAllowedValue(null));
        assertFalse(details.isAllowedValue("Other"));
    }

    @Test
    void doesNotLogArgumentRejectionAsAnXmlParsingWarning() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(ReceivingAction.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ActionException failure = incomingRemoteCallRestricted("SetMode", "NewMode", "", "Normal");
            assertEquals(ErrorCode.ARGUMENT_VALUE_OUT_OF_RANGE.getCode(), failure.getErrorCode());
            failure = incomingRemoteCallRestricted("SetModeWithCustomFault", "NewMode", "Unknown", "Normal");
            assertEquals(710, failure.getErrorCode());

            assertEquals(2, appender.list.stream().filter(event -> event.getLevel() == Level.DEBUG
                    && event.getFormattedMessage().startsWith("Rejected action argument:")).count());
            assertTrue(appender.list.stream().noneMatch(
                    event -> event.getLevel().isGreaterOrEqual(Level.WARN) || event.getThrowableProxy() != null));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    /**
     * Invokes an action of {@link ActionSampleData.LocalTestServiceWithRestrictedValues} with the given
     * input value, asserts the state of the service implementation afterwards and returns the failure, if any.
     */
    protected ActionException incomingRemoteCallRestricted(String actionName, String argumentName, String value,
            Object expectedState) throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        LocalDevice ld = ActionSampleData.createTestDevice(ActionSampleData.LocalTestServiceWithRestrictedValues.class);
        LocalService service = ld.getServices()[0];
        upnpService.getRegistry().addDevice(ld);

        Action action = service.getAction(actionName);

        URI controlURI = upnpService.getConfiguration().getNamespace().getControlPath(service);
        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.POST, controlURI);
        addMandatoryRequestHeaders(service, action, request);
        request.setBody(UpnpMessage.BodyType.STRING,
                "<?xml version=\"1.0\"?>\n" + " <s:Envelope\n"
                        + "     xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"\n"
                        + "     s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">\n" + "   <s:Body>\n"
                        + "     <u:" + actionName + " xmlns:u=\"urn:schemas-upnp-org:service:Dimming:1\">\n"
                        + "       <" + argumentName + ">" + value + "</" + argumentName + ">\n" + "     </u:"
                        + actionName + ">\n" + "   </s:Body>\n" + " </s:Envelope>");

        ReceivingAction prot = new ReceivingAction(upnpService, request);

        prot.run();

        StreamResponseMessage response = prot.getOutputMessage();
        assertNotNull(response);

        ActionSampleData.LocalTestServiceWithRestrictedValues impl = (ActionSampleData.LocalTestServiceWithRestrictedValues) service
                .getManager().getImplementation();
        assertEquals(expectedState,
                argumentName.equals("NewMode") ? impl.getMode() : (Object) impl.getLoadLevelTarget());

        IncomingActionResponseMessage responseMessage = new IncomingActionResponseMessage(response);
        ActionInvocation responseInvocation = new ActionInvocation(action);
        upnpService.getConfiguration().getSoapActionProcessor().readBody(responseMessage, responseInvocation);

        assertEquals(response.getOperation().isFailed(), responseInvocation.getFailure() != null);
        return responseInvocation.getFailure();
    }

    @Test
    void incomingRemoteCallControlURINotFound() throws Exception {
        // Register local device and its service
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        LocalDevice ld = ActionSampleData.createTestDevice();
        LocalService service = ld.getServices()[0];
        upnpService.getRegistry().addDevice(ld);

        Action action = service.getAction("SetTarget");

        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.POST,
                URI.create("/some/random/123/uri"));
        addMandatoryRequestHeaders(service, action, request);
        request.setBody(UpnpMessage.BodyType.STRING, SET_REQUEST);

        ReceivingAction prot = new ReceivingAction(upnpService, request);

        prot.run();

        UpnpMessage<UpnpResponse> response = prot.getOutputMessage();

        assertNull(response);
        // The StreamServer will send a 404 response
    }

    @Test
    void incomingRemoteCallMethodException() throws Exception {
        // Register local device and its service
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        LocalDevice ld = ActionSampleData.createTestDevice(ActionSampleData.LocalTestServiceThrowsException.class);
        LocalService service = ld.getServices()[0];
        upnpService.getRegistry().addDevice(ld);

        Action action = service.getAction("SetTarget");

        URI controlURI = upnpService.getConfiguration().getNamespace().getControlPath(service);
        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.POST, controlURI);
        addMandatoryRequestHeaders(service, action, request);

        request.setBody(UpnpMessage.BodyType.STRING, SET_REQUEST);

        ReceivingAction prot = new ReceivingAction(upnpService, request);

        prot.run();

        StreamResponseMessage response = prot.getOutputMessage();

        assertNotNull(response);
        assertTrue(response.getOperation().isFailed());
        assertTrue(response.getHeaders().getFirstHeader(UpnpHeader.Type.CONTENT_TYPE, ContentTypeHeader.class)
                .isUDACompliantXML());
        assertNotNull(response.getHeaders().getFirstHeader(UpnpHeader.Type.EXT, EXTHeader.class));
        assertEquals(new ServerHeader().getValue(),
                response.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER, ServerHeader.class).getValue());

        IncomingActionResponseMessage responseMessage = new IncomingActionResponseMessage(response);
        ActionInvocation responseInvocation = new ActionInvocation(action);
        upnpService.getConfiguration().getSoapActionProcessor().readBody(responseMessage, responseInvocation);

        ActionException ex = responseInvocation.getFailure();
        assertNotNull(ex);

        assertEquals(ErrorCode.ACTION_FAILED.getDescription() + ". Something is wrong.", ex.getMessage());
    }

    @Test
    void methodExceptionCauseIsNotReported() throws Exception {
        // The message of the thrown exception is the error description, the messages of its causes are not
        assertEquals(ErrorCode.ACTION_FAILED.getDescription() + ". Something is wrong.",
                executeSetTarget(ActionSampleData.LocalTestServiceThrowsExceptionWithCause.class).getMessage());
        assertEquals(ErrorCode.ACTION_FAILED.getDescription() + ". java.lang.IllegalStateException.",
                executeSetTarget(ActionSampleData.LocalTestServiceThrowsCauseOnly.class).getMessage());
    }

    @Test
    void causeOfFailureIsThrownException() throws Exception {
        assertInstanceOf(IllegalStateException.class,
                executeSetTarget(ActionSampleData.LocalTestServiceThrowsExceptionWithCause.class).getCause());

        ActionException ex = executeSetTarget(ActionSampleData.LocalTestServiceThrowsError.class);
        assertInstanceOf(AssertionError.class, ex.getCause());
        assertEquals(ErrorCode.ACTION_FAILED.getDescription() + ". Something is wrong.", ex.getMessage());
    }

    @Test
    void getterExceptionCauseIsNotReportedByQueryStateVariable() throws Exception {
        LocalService service = ActionSampleData
                .createTestDevice(ActionSampleData.LocalTestServiceGetterThrowsCauseOnly.class).getServices()[0];
        ActionInvocation invocation = new ActionInvocation(service.getQueryStateVariableAction());
        invocation.setInput("varName", "Broken");

        service.getExecutor(invocation.getAction()).execute(invocation);

        assertNotNull(invocation.getFailure());
        assertEquals(ErrorCode.ACTION_FAILED.getDescription() + ". java.lang.IllegalStateException.",
                invocation.getFailure().getMessage());
    }

    protected ActionException executeSetTarget(Class<?> serviceClass) throws Exception {
        LocalService service = ActionSampleData.createTestDevice(serviceClass).getServices()[0];
        ActionInvocation invocation = new ActionInvocation(service.getAction("SetTarget"));
        invocation.setInput("NewTargetValue", true);

        service.getExecutor(invocation.getAction()).execute(invocation);

        ActionException ex = invocation.getFailure();
        assertNotNull(ex);
        assertEquals(ErrorCode.ACTION_FAILED.getCode(), ex.getErrorCode());
        return ex;
    }

    @Test
    void incomingRemoteCallNoContentType() throws Exception {

        // Register local device and its service
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        LocalDevice ld = ActionSampleData.createTestDevice();
        LocalService service = ld.getServices()[0];
        upnpService.getRegistry().addDevice(ld);

        Action action = service.getAction("GetTarget");

        URI controlURI = upnpService.getConfiguration().getNamespace().getControlPath(service);
        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.POST, controlURI);
        SoapActionType actionType = new SoapActionType(service.getServiceType(), action.getName());
        request.getHeaders().add(UpnpHeader.Type.SOAPACTION, new SoapActionHeader(actionType));
        // NO CONTENT TYPE!
        request.setBody(UpnpMessage.BodyType.STRING, GET_REQUEST);

        ReceivingAction prot = new ReceivingAction(upnpService, request);

        prot.run();

        StreamResponseMessage response = prot.getOutputMessage();

        assertNotNull(response);
        assertFalse(response.getOperation().isFailed());
        assertTrue(response.getHeaders().getFirstHeader(UpnpHeader.Type.CONTENT_TYPE, ContentTypeHeader.class)
                .isUDACompliantXML());
        assertNotNull(response.getHeaders().getFirstHeader(UpnpHeader.Type.EXT, EXTHeader.class));
        assertEquals(new ServerHeader().getValue(),
                response.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER, ServerHeader.class).getValue());

        IncomingActionResponseMessage responseMessage = new IncomingActionResponseMessage(response);
        ActionInvocation responseInvocation = new ActionInvocation(action);
        upnpService.getConfiguration().getSoapActionProcessor().readBody(responseMessage, responseInvocation);

        assertNotNull(responseInvocation.getOutput("RetTargetValue"));
    }

    @Test
    void incomingRemoteCallWrongContentType() {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.POST,
                URI.create("/some/random/123/uri"));
        request.getHeaders().add(UpnpHeader.Type.CONTENT_TYPE,
                new ContentTypeHeader(MimeType.valueOf("some/randomtype")));
        request.setBody(UpnpMessage.BodyType.STRING, SET_REQUEST);

        ReceivingAction prot = new ReceivingAction(upnpService, request);

        prot.run();

        StreamResponseMessage response = prot.getOutputMessage();

        assertNotNull(response);
        assertEquals(UpnpResponse.Status.UNSUPPORTED_MEDIA_TYPE.getStatusCode(),
                response.getOperation().getStatusCode());
    }

    @Test
    void incomingRemoteCallQueryStateVariable() throws Exception {
        // Register local device and its service
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        LocalDevice ld = ActionSampleData.createTestDevice();
        LocalService service = ld.getServices()[0];
        upnpService.getRegistry().addDevice(ld);

        Action action = service.getAction(QueryStateVariableAction.ACTION_NAME);

        URI controlURI = upnpService.getConfiguration().getNamespace().getControlPath(service);
        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.POST, controlURI);
        request.getHeaders().add(UpnpHeader.Type.CONTENT_TYPE,
                new ContentTypeHeader(ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8));
        request.getHeaders().add(UpnpHeader.Type.SOAPACTION,
                new SoapActionHeader(new SoapActionType(SoapActionType.MAGIC_CONTROL_NS,
                        SoapActionType.MAGIC_CONTROL_TYPE, null, action.getName()))

        );
        request.setBody(UpnpMessage.BodyType.STRING, QUERY_STATE_VARIABLE_REQUEST);

        ReceivingAction prot = new ReceivingAction(upnpService, request);

        prot.run();

        StreamResponseMessage response = prot.getOutputMessage();

        assertNotNull(response);
        assertFalse(response.getOperation().isFailed());
        assertTrue(response.getHeaders().getFirstHeader(UpnpHeader.Type.CONTENT_TYPE, ContentTypeHeader.class)
                .isUDACompliantXML());
        assertNotNull(response.getHeaders().getFirstHeader(UpnpHeader.Type.EXT, EXTHeader.class));
        assertEquals(new ServerHeader().getValue(),
                response.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER, ServerHeader.class).getValue());

        IncomingActionResponseMessage responseMessage = new IncomingActionResponseMessage(response);
        ActionInvocation responseInvocation = new ActionInvocation(action);
        upnpService.getConfiguration().getSoapActionProcessor().readBody(responseMessage, responseInvocation);

        assertEquals("return", responseInvocation.getOutput()[0].getArgument().getName());
        assertEquals("0", responseInvocation.getOutput()[0].toString());
    }

    protected void addMandatoryRequestHeaders(Service service, Action action, StreamRequestMessage request) {
        request.getHeaders().add(UpnpHeader.Type.CONTENT_TYPE,
                new ContentTypeHeader(ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8));

        SoapActionType actionType = new SoapActionType(service.getServiceType(), action.getName());
        request.getHeaders().add(UpnpHeader.Type.SOAPACTION, new SoapActionHeader(actionType));
        // Not mandatory but only for the tests
        request.getHeaders().add(UpnpHeader.Type.USER_AGENT, new UserAgentHeader("foo/bar"));
    }
}
