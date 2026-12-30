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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

class SAXParserTest {

    @Test
    void endOfElementSeesItsOwnAttributes() throws Exception {
        assertEquals(List.of("c[3]", "b[2]", "d[null]", "a[1]"), parse("<a id='1'><b id='2'><c id='3'/></b><d/></a>"));
    }

    @Test
    void endOfEnclosingElementsDoesNotRepeatNestedAttributes() throws Exception {
        assertEquals(List.of("a[3]", "a[null]", "a[null]", "root[null]"),
                parse("<root><a><a><a id='3'/></a></a></root>"));
    }

    @Test
    void endOfElementDoesNotSeeAttributesReadByChildHandler() throws Exception {
        assertEquals(List.of("b[2]", "a[1]", "root[null]"),
                parse("<root><a id='1'><child id='3'><c id='4'/></child><b id='2'/></a></root>"));
    }

    /**
     * @return The <code>name[id]</code> of each element whose end the handler has seen, an element <code>child</code>
     *         is read by a handler of its own.
     */
    private static List<String> parse(String xml) throws Exception {
        SAXParser parser = new SAXParser();
        List<String> ended = new ArrayList<>();
        new SAXParser.Handler<>(ended, parser) {
            @Override
            public void startElement(String uri, String localName, String qName, Attributes attributes)
                    throws SAXException {
                super.startElement(uri, localName, qName, attributes);
                if ("child".equals(localName)) {
                    new SAXParser.Handler<>(getInstance(), this) {
                        @Override
                        protected boolean isLastElement(String uri, String localName, String qName) {
                            return "child".equals(localName);
                        }
                    };
                }
            }

            @Override
            public void endElement(String uri, String localName, String qName) throws SAXException {
                super.endElement(uri, localName, qName);
                getInstance().add(localName + "[" + getAttributes().getValue("id") + "]");
            }
        };
        parser.parse(new InputSource(new StringReader(xml)));
        return ended;
    }
}
