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
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.StringReader;

import javax.xml.transform.Source;
import javax.xml.transform.stream.StreamSource;
import javax.xml.xpath.XPath;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.xml.sax.SAXException;

/**
 * The documents a {@link DOMParser} reads must not be able to make it read local files.
 */
class DOMParserTest {

    private static final String VALID_TEXT = "content of a local file";

    // Only accepts a root element with the content of the local file
    private static final String SCHEMA = "<xs:schema xmlns:xs=\"http://www.w3.org/2001/XMLSchema\">"
            + "<xs:element name=\"root\"><xs:simpleType><xs:restriction base=\"xs:string\">"
            + "<xs:enumeration value=\"" + VALID_TEXT + "\"/>"
            + "</xs:restriction></xs:simpleType></xs:element></xs:schema>";

    @Test
    void parsesDocumentWithAndWithoutValidation() throws Exception {
        assertEquals("text", rootContent(new TestParser().parse("<root>text</root>", true)));
        assertEquals("text", rootContent(new TestParser().parse("<root>text</root>", false)));
    }

    @Test
    void xIncludeElementIsLeftUnexpanded() throws Exception {
        String namespace = "http://www.w3.org/2001/XInclude";
        TestDOM dom = new TestParser()
                .parse("<root><xi:include xmlns:xi=\"" + namespace + "\" href=\"urn:test:include\"/></root>", true);

        assertEquals(1, dom.getW3CDocument().getElementsByTagNameNS(namespace, "include").getLength());
    }

    @Test
    void resolverRejectsExternalReferences() {
        assertThrows(SAXException.class, () -> new TestParser().resolveEntity(null, "urn:test:external"));
    }

    @Test
    void escapesText() {
        assertEquals("&#60;a b=&#34;c&#34;&#62; &#38;\n  d", DOMParser.escape("<a b=\"c\"> &\n  d"));
        assertEquals("a<br/>  b", DOMParser.escape("a\n  b", true, false));
        assertEquals("a\n&#160;&#160;b  c\nd", DOMParser.escape("a\n  b  c\nd", false, true));
        assertEquals("a<br/>&#160;&#160;$1\\<br/>c", DOMParser.escape("a\n  $1\\\nc", true, true));
        assertEquals("  a", DOMParser.escape("  a", true, true));
    }

    @Test
    void printsOrdinaryXml() throws Exception {
        assertEquals("<root>text</root>", new TestParser().print("<root>text</root>", 0, false));
    }

    @Test
    void validatesAgainstLocalSchema() {
        TestParser parser = new TestParser(new StreamSource(new StringReader(SCHEMA)));

        assertDoesNotThrow(() -> parser.validate("<root>" + VALID_TEXT + "</root>"));
        assertThrows(ParserException.class, () -> parser.validate("<root>text</root>"));
    }

    private static String rootContent(TestDOM dom) {
        return dom.getW3CDocument().getDocumentElement().getTextContent();
    }

    private static class TestParser extends DOMParser<TestDOM> {

        TestParser(Source... schemaSources) {
            super(schemaSources.length > 0 ? schemaSources : null);
        }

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
}
