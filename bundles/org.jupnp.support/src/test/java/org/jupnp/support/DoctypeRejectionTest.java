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
package org.jupnp.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.transform.Source;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.jupnp.support.contentdirectory.DIDLParser;
import org.jupnp.support.lastchange.LastChange;
import org.jupnp.support.messagebox.parser.MessageDOMParser;
import org.jupnp.support.model.DIDLContent;
import org.jupnp.support.renderingcontrol.lastchange.RenderingControlLastChangeParser;
import org.jupnp.support.renderingcontrol.lastchange.RenderingControlVariable;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.XMLFilterImpl;

/**
 * The parsers of this bundle refuse a document type declaration, also with XML providers that cannot be configured to
 * do so, such as Android's.
 */
class DoctypeRejectionTest {

    private static final String DOCUMENT_BUILDER_FACTORY = "javax.xml.parsers.DocumentBuilderFactory";
    private static final String SAX_DRIVER = "org.xml.sax.driver";

    private static final String DOCTYPE = "<?xml version=\"1.0\"?><!DOCTYPE root [<!ELEMENT root ANY>]>";

    private final Map<String, String> replacedProviders = new HashMap<>();

    /**
     * Parses a document that starts with the given prolog and checks its content.
     */
    @FunctionalInterface
    interface DocumentReader {
        void read(String prolog) throws Exception;
    }

    static Stream<Arguments> readers() {
        return Stream.of(reader("DIDL-Lite", prolog -> {
            DIDLContent content = new DIDLParser().parse(prolog + "<DIDL-Lite xmlns=\"" + DIDLContent.NAMESPACE_URI
                    + "\"><desc id=\"1\" nameSpace=\"urn:test\"/></DIDL-Lite>");
            assertEquals(1, content.getDescMetadata().size());
        }), reader("LastChange", prolog -> {
            LastChange lastChange = new LastChange(new NonValidatingLastChangeParser(),
                    prolog + "<Event xmlns=\"urn:schemas-upnp-org:metadata-1-0/RCS/\"><InstanceID val=\"0\">"
                            + "<HorizontalKeystone val=\"-5\"/></InstanceID></Event>");
            assertEquals((short) -5,
                    lastChange.getEventedValue(0, RenderingControlVariable.HorizontalKeystone.class).getValue());
        }), reader("MessageBox",
                prolog -> assertEquals("Message",
                        new MessageDOMParser()
                                .parse(prolog + "<Message xmlns=\"urn:samsung-com:messagebox-1-0\"/>", false)
                                .getW3CDocument().getDocumentElement().getLocalName())));
    }

    private static Arguments reader(String name, DocumentReader reader) {
        return Arguments.of(name, reader);
    }

    @BeforeEach
    void useAndroidProviders() {
        replacedProviders.put(DOCUMENT_BUILDER_FACTORY,
                System.setProperty(DOCUMENT_BUILDER_FACTORY, AndroidDocumentBuilderFactory.class.getName()));
        replacedProviders.put(SAX_DRIVER, System.setProperty(SAX_DRIVER, AndroidXMLReader.class.getName()));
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
    void parsesDocumentWithoutDoctype(String name, DocumentReader reader) throws Exception {
        reader.read("");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("readers")
    void rejectsDoctype(String name, DocumentReader reader) {
        Throwable cause = assertThrows(Exception.class, () -> reader.read(DOCTYPE));
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        assertEquals("XML document type declarations are disabled", cause.getMessage());
    }

    /**
     * Android has no support for XML schemas, see {@link RenderingControlLastChangeParser}.
     */
    private static class NonValidatingLastChangeParser extends RenderingControlLastChangeParser {
        @Override
        protected Source[] getSchemaSources() {
            return null;
        }
    }

    /**
     * Ignores the features it does not know, like the reader of Android.
     */
    public static class AndroidXMLReader extends XMLFilterImpl {

        public AndroidXMLReader() throws ParserConfigurationException, SAXException {
            SAXParserFactory factory = SAXParserFactory.newDefaultInstance();
            factory.setNamespaceAware(true);
            setParent(factory.newSAXParser().getXMLReader());
        }

        @Override
        public void setFeature(String name, boolean value) {
        }

        @Override
        public boolean getFeature(String name) {
            return false;
        }
    }

    /**
     * Rejects all attributes and the features it does not know, like the factory of Android.
     */
    public static class AndroidDocumentBuilderFactory extends DocumentBuilderFactory {

        @Override
        public DocumentBuilder newDocumentBuilder() throws ParserConfigurationException {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
            factory.setNamespaceAware(isNamespaceAware());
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
