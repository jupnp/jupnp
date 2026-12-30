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
package org.jupnp.xml;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.xpath.XPath;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.jupnp.binding.xml.DescriptorBindingException;
import org.jupnp.binding.xml.DeviceDescriptorBinder;
import org.jupnp.binding.xml.RecoveringUDA10DeviceDescriptorBinderImpl;
import org.jupnp.binding.xml.RecoveringUDA10ServiceDescriptorBinderImpl;
import org.jupnp.binding.xml.RecoveringUDA10ServiceDescriptorBinderSAXImpl;
import org.jupnp.binding.xml.ServiceDescriptorBinder;
import org.jupnp.binding.xml.UDA10DeviceDescriptorBinderImpl;
import org.jupnp.binding.xml.UDA10DeviceDescriptorBinderSAXImpl;
import org.jupnp.binding.xml.UDA10ServiceDescriptorBinderImpl;
import org.jupnp.binding.xml.UDA10ServiceDescriptorBinderSAXImpl;
import org.jupnp.control.ActionSampleData;
import org.jupnp.data.SampleData;
import org.jupnp.data.SampleDeviceRoot;
import org.jupnp.data.SampleServiceOne;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.action.ActionInvocation;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.control.IncomingActionRequestMessage;
import org.jupnp.model.message.control.IncomingActionResponseMessage;
import org.jupnp.model.message.gena.IncomingEventRequestMessage;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.message.header.SoapActionHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.Action;
import org.jupnp.model.meta.LocalService;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.meta.StateVariable;
import org.jupnp.model.meta.StateVariableTypeDetails;
import org.jupnp.model.types.Datatype;
import org.jupnp.model.types.SoapActionType;
import org.jupnp.model.types.UDAServiceId;
import org.jupnp.model.types.UDAServiceType;
import org.jupnp.transport.impl.GENAEventProcessorImpl;
import org.jupnp.transport.impl.SOAPActionProcessorImpl;
import org.jupnp.util.io.IO;
import org.jupnp.xml.DoctypeRejectingInputSource.DoctypeException;
import org.w3c.dom.Document;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * Every parser of received XML refuses a document type declaration, also with XML providers that cannot be configured
 * to do so, such as Android's.
 */
class DoctypeRejectingDocumentBuilderFactoryTest {

    private static final String DOCUMENT_BUILDER_FACTORY = "javax.xml.parsers.DocumentBuilderFactory";
    private static final String SAX_DRIVER = "org.xml.sax.driver";

    private static final String DOCTYPE = "<?xml version=\"1.0\"?><!-- comment --><!DOCTYPE root [<!ELEMENT root ANY>]>";

    private static final String ENVELOPE_START = "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\">"
            + "<s:Body>";
    private static final String ENVELOPE_END = "</s:Body></s:Envelope>";
    private static final String SERVICE_NAMESPACE = " xmlns:u=\"urn:schemas-upnp-org:service:SwitchPower:1\"";

    private final Map<String, String> replacedProviders = new HashMap<>();

    @TempDir
    Path directory;

    /**
     * Parses a document that starts with the given prolog and checks its content.
     */
    @FunctionalInterface
    interface DocumentReader {
        void read(String prolog) throws Exception;
    }

    static Stream<Arguments> readers() {
        return Stream.of(deviceReader(new UDA10DeviceDescriptorBinderImpl()),
                deviceReader(new RecoveringUDA10DeviceDescriptorBinderImpl()),
                deviceReader(new UDA10DeviceDescriptorBinderSAXImpl()),
                serviceReader(new UDA10ServiceDescriptorBinderImpl()),
                serviceReader(new UDA10ServiceDescriptorBinderSAXImpl()),
                reader("SOAP request", UnsupportedDataException.class,
                        DoctypeRejectingDocumentBuilderFactoryTest::readActionRequest),
                reader("SOAP response", UnsupportedDataException.class,
                        DoctypeRejectingDocumentBuilderFactoryTest::readActionResponse),
                reader("GENA event", UnsupportedDataException.class,
                        DoctypeRejectingDocumentBuilderFactoryTest::readEvent),
                reader("GENA factory", SAXException.class,
                        prolog -> assertRoot(new TestGENAEventProcessor().createDocumentBuilderFactory()
                                .newDocumentBuilder().parse(new InputSource(new StringReader(prolog + "<root/>"))))),
                reader("DOMParser with string", ParserException.class,
                        prolog -> assertRoot(new TestParser().parse(prolog + "<root/>", false).getW3CDocument())),
                reader("DOMParser with stream", ParserException.class, prolog -> assertRoot(new TestParser()
                        .parse(new ByteArrayInputStream((prolog + "<root/>").getBytes(StandardCharsets.UTF_8)), false)
                        .getW3CDocument())));
    }

    private static Arguments reader(String name, Class<? extends Exception> expected, DocumentReader reader) {
        return Arguments.of(name, expected, reader);
    }

    private static Arguments deviceReader(DeviceDescriptorBinder binder) {
        return reader(binder.getClass().getSimpleName(), DescriptorBindingException.class, prolog -> {
            RemoteDevice device = binder.describe(new RemoteDevice(SampleData.createRemoteDeviceIdentity()),
                    prolog + readResource("/descriptors/device/uda10.xml"));
            SampleDeviceRoot.assertMatch(device, SampleData.createRemoteDevice());
        });
    }

    private static Arguments serviceReader(ServiceDescriptorBinder binder) {
        return reader(binder.getClass().getSimpleName(), DescriptorBindingException.class, prolog -> {
            RemoteService service = binder.describe(SampleData.createUndescribedRemoteService(),
                    prolog + readResource("/descriptors/service/uda10.xml"));
            SampleServiceOne.assertMatch(service, SampleData.getFirstService(SampleData.createRemoteDevice()));
        });
    }

    private static String readResource(String name) throws Exception {
        return IO.readLines(DoctypeRejectingDocumentBuilderFactoryTest.class.getResourceAsStream(name));
    }

    private static void readActionRequest(String prolog) throws Exception {
        LocalService<?> service = ActionSampleData.createTestDevice().getServices()[0];
        Action<?> action = service.getAction("SetTarget");
        StreamRequestMessage message = new StreamRequestMessage(UpnpRequest.Method.POST, URI.create("/control"));
        message.getHeaders().add(UpnpHeader.Type.CONTENT_TYPE,
                new ContentTypeHeader(ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8));
        message.getHeaders().add(UpnpHeader.Type.SOAPACTION,
                new SoapActionHeader(new SoapActionType(service.getServiceType(), action.getName())));
        message.setBody(prolog + ENVELOPE_START + "<u:SetTarget" + SERVICE_NAMESPACE
                + "><NewTargetValue>1</NewTargetValue></u:SetTarget>" + ENVELOPE_END);

        ActionInvocation<?> invocation = new ActionInvocation<>(action);
        new SOAPActionProcessorImpl().readBody(new IncomingActionRequestMessage(message, service), invocation);
        assertEquals(true, invocation.getInput("NewTargetValue").getValue());
    }

    private static void readActionResponse(String prolog) throws Exception {
        Action<?> action = ActionSampleData.createTestDevice().getServices()[0].getAction("GetTarget");
        StreamResponseMessage message = new StreamResponseMessage(prolog + ENVELOPE_START + "<u:GetTargetResponse"
                + SERVICE_NAMESPACE + "><RetTargetValue>1</RetTargetValue></u:GetTargetResponse>" + ENVELOPE_END);

        ActionInvocation<?> invocation = new ActionInvocation<>(action);
        new SOAPActionProcessorImpl().readBody(new IncomingActionResponseMessage(message), invocation);
        assertEquals(true, invocation.getOutput("RetTargetValue").getValue());
    }

    private static void readEvent(String prolog) throws Exception {
        StateVariable<RemoteService> status = new StateVariable<>("Status",
                new StateVariableTypeDetails(Datatype.Builtin.I4.getDatatype()));
        RemoteService service = new RemoteService(new UDAServiceType("Test"), new UDAServiceId("Test"),
                URI.create("/scpd"), URI.create("/control"), URI.create("/event"), new Action[0],
                new StateVariable[] { status });
        StreamRequestMessage message = new StreamRequestMessage(UpnpRequest.Method.NOTIFY, URI.create("/callback"));
        message.setBody(UpnpMessage.BodyType.STRING,
                prolog + "<e:propertyset xmlns:e=\"urn:schemas-upnp-org:event-1-0\">"
                        + "<e:property><Status>1</Status></e:property></e:propertyset>");

        IncomingEventRequestMessage event = new IncomingEventRequestMessage(message, service);
        new GENAEventProcessorImpl().readBody(event);
        assertEquals(1, event.getStateVariableValues().get(0).getValue());
    }

    private static void assertRoot(Document document) {
        assertEquals("root", document.getDocumentElement().getLocalName());
    }

    @BeforeEach
    void useAndroidProviders() {
        replacedProviders.put(DOCUMENT_BUILDER_FACTORY,
                System.setProperty(DOCUMENT_BUILDER_FACTORY, AndroidDocumentBuilderFactory.class.getName()));
        replacedProviders.put(SAX_DRIVER,
                System.setProperty(SAX_DRIVER, DoctypeRejectingFilterTest.AndroidXMLReader.class.getName()));
    }

    @AfterEach
    void restoreProviders() {
        replacedProviders.forEach((property, provider) -> {
            if (provider == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, provider);
            }
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("readers")
    void parsesDocumentWithoutDoctype(String name, Class<? extends Exception> expected, DocumentReader reader)
            throws Exception {
        reader.read("");
        reader.read("<?xml version=\"1.0\"?><!-- <!DOCTYPE root> -->");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("readers")
    void rejectsDoctype(String name, Class<? extends Exception> expected, DocumentReader reader) {
        Throwable cause = assertThrows(expected, () -> reader.read(DOCTYPE));
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        assertInstanceOf(DoctypeException.class, cause);
    }

    static Stream<ServiceDescriptorBinder> recoveringServiceBinders() {
        return Stream.of(new RecoveringUDA10ServiceDescriptorBinderImpl(),
                new RecoveringUDA10ServiceDescriptorBinderSAXImpl());
    }

    @ParameterizedTest
    @MethodSource("recoveringServiceBinders")
    void recoveringServiceBinderIgnoresDescriptorWithDoctype(ServiceDescriptorBinder binder) throws Exception {
        String descriptor = readResource("/descriptors/service/uda10.xml");
        assertNotNull(binder.describe(SampleData.createUndescribedRemoteService(), descriptor));
        assertNull(binder.describe(SampleData.createUndescribedRemoteService(), DOCTYPE + descriptor));
    }

    @Test
    void rejectsDoctypeInEveryKindOfInput() throws Exception {
        Path accepted = Files.writeString(directory.resolve("accepted.xml"), "<root/>");
        Path rejected = Files.writeString(directory.resolve("rejected.xml"), DOCTYPE + "<root/>");
        DocumentBuilder builder = XmlParserSecurity.newDocumentBuilderFactory().newDocumentBuilder();

        assertRoot(builder.parse(accepted.toFile()));
        assertRoot(builder.parse(accepted.toUri().toString()));
        assertRoot(new TestParser().parse(accepted.toUri().toURL(), false).getW3CDocument());
        assertThrows(SAXException.class, () -> builder.parse(rejected.toFile()));
        assertThrows(SAXException.class, () -> builder.parse(rejected.toUri().toString()));
        assertThrows(ParserException.class, () -> new TestParser().parse(rejected.toUri().toURL(), false));
    }

    @Test
    void appliesConfigurationToFactoryAndBuilder() throws Exception {
        DocumentBuilderFactory factory = XmlParserSecurity.newDocumentBuilderFactory();
        assertTrue(factory.isNamespaceAware());
        factory.setIgnoringComments(true);
        assertTrue(factory.isIgnoringComments());
        assertThrows(IllegalArgumentException.class, () -> factory.setAttribute("unknown", ""));
        assertThrows(ParserConfigurationException.class, () -> factory.setFeature("unknown", true));

        DocumentBuilder builder = factory.newDocumentBuilder();
        assertTrue(builder.isNamespaceAware());
        assertFalse(builder.isValidating());
        assertNotNull(builder.getDOMImplementation());
        assertNotNull(builder.newDocument());
        Document document = builder.parse(new InputSource(new StringReader("<root><!-- comment --></root>")));
        assertFalse(document.getDocumentElement().hasChildNodes());
    }

    @Test
    void keepsFactoryRefusingDoctype() {
        System.clearProperty(DOCUMENT_BUILDER_FACTORY);
        assertSame(DocumentBuilderFactory.newInstance().getClass(),
                XmlParserSecurity.newDocumentBuilderFactory().getClass());
    }

    @Test
    void keepsFactoryOfApplication() {
        TestParser parser = new TestParser() {
            @Override
            public DocumentBuilderFactory createFactory(boolean validating) {
                return DocumentBuilderFactory.newDefaultInstance();
            }
        };
        assertDoesNotThrow(() -> parser.parse(DOCTYPE + "<root/>", false));
    }

    private static class TestGENAEventProcessor extends GENAEventProcessorImpl {
        @Override
        public DocumentBuilderFactory createDocumentBuilderFactory() {
            return super.createDocumentBuilderFactory();
        }
    }

    private static class TestParser extends DOMParser<TestDOM> {
        @Override
        protected TestDOM createDOM(Document document) {
            return new TestDOM(document);
        }
    }

    private static class TestDOM extends DOM {

        TestDOM(Document document) {
            super(document);
        }

        @Override
        public String getRootElementNamespace() {
            return null;
        }

        @Override
        public DOMElement getRoot(XPath xpath) {
            return null;
        }

        @Override
        public DOM copy() {
            return new TestDOM((Document) getW3CDocument().cloneNode(true));
        }
    }

    /**
     * Behaves like the factory of Android, which rejects all attributes and the features it does not know.
     */
    public static class AndroidDocumentBuilderFactory extends DocumentBuilderFactory {

        @Override
        public DocumentBuilder newDocumentBuilder() throws ParserConfigurationException {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
            factory.setNamespaceAware(isNamespaceAware());
            factory.setIgnoringComments(isIgnoringComments());
            return factory.newDocumentBuilder();
        }

        @Override
        public void setAttribute(String name, Object value) {
            throw new IllegalArgumentException(name);
        }

        @Override
        public Object getAttribute(String name) {
            throw new IllegalArgumentException(name);
        }

        @Override
        public void setFeature(String name, boolean value) throws ParserConfigurationException {
            throw new ParserConfigurationException(name);
        }

        @Override
        public boolean getFeature(String name) throws ParserConfigurationException {
            throw new ParserConfigurationException(name);
        }
    }
}
