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

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.jupnp.transport.impl.GENAEventProcessorImpl;
import org.w3c.dom.Document;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * Verifies that XML parsing rejects document type declarations while preserving ordinary XML.
 */
class XmlParserSecurityTest {

    private static final String DOCTYPE = "<!DOCTYPE root><root/>";

    @Test
    void domRejectsDoctype() throws Exception {
        var factory = XmlParserSecurity.newDocumentBuilderFactory();
        var builder = factory.newDocumentBuilder();
        Document document = builder.parse(new InputSource(new StringReader("<root/>")));
        assertEquals("root", document.getDocumentElement().getLocalName());
        assertThrows(SAXException.class, () -> builder.parse(new InputSource(new StringReader(DOCTYPE))));
    }

    @Test
    void validatingDomDisablesXInclude() throws ParserException {
        var parser = new DOMParser<DOM>() {
            @Override
            protected DOM createDOM(Document document) {
                throw new UnsupportedOperationException();
            }
        };
        assertFalse(parser.createFactory(true).isXIncludeAware());
    }

    @Test
    void genaDocumentBuilderFactoryRejectsDoctype() throws Exception {
        var factory = new GENAEventProcessorImpl() {
            @Override
            public DocumentBuilderFactory createDocumentBuilderFactory() {
                return super.createDocumentBuilderFactory();
            }
        }.createDocumentBuilderFactory();
        var builder = factory.newDocumentBuilder();
        assertThrows(SAXException.class, () -> builder.parse(new InputSource(new StringReader(DOCTYPE))));
    }

    @Test
    void saxRejectsDoctype() throws Exception {
        var parser = new SAXParser();
        assertDoesNotThrow(() -> parser.parse(new InputSource(new StringReader("<root/>"))));
        assertThrows(ParserException.class, () -> parser.parse(new InputSource(new StringReader(DOCTYPE))));
    }
}
