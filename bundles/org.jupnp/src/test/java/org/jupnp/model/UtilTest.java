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
package org.jupnp.model;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.io.StringWriter;
import java.net.InetAddress;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.jupnp.util.URIUtil;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

class UtilTest {

    protected final DocumentBuilderFactory documentBuilderFactory = DocumentBuilderFactory.newInstance();
    protected final DocumentBuilder documentBuilder;

    public UtilTest() {
        try {
            this.documentBuilderFactory.setNamespaceAware(true);
            this.documentBuilder = documentBuilderFactory.newDocumentBuilder();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void validUDAName() {
        assertFalse(ModelUtil.isValidUDAName("in-valid"));

        assertTrue(ModelUtil.isValidUDAName("a_valid"));
        assertTrue(ModelUtil.isValidUDAName("A_valid"));
        assertTrue(ModelUtil.isValidUDAName("1_valid"));
        assertTrue(ModelUtil.isValidUDAName("_valid"));

        assertTrue(ModelUtil.isValidUDAName("Some_Valid.Name"));
        assertFalse(ModelUtil.isValidUDAName("XML_invalid"));
        assertFalse(ModelUtil.isValidUDAName("xml_invalid"));
    }

    @Test
    void csvToString() {
        Object[] plainStrings = new Object[] { "foo", "bar", "baz" };
        assertEquals("foo,bar,baz", ModelUtil.toCommaSeparatedList(plainStrings));

        Object[] commaStrings = new Object[] { "foo,", "bar", "b,az" };
        assertEquals("foo\\,,bar,b\\,az", ModelUtil.toCommaSeparatedList(commaStrings));

        Object[] backslashStrings = new Object[] { "f\\oo", "b,ar", "b\\az" };
        assertEquals("f\\\\oo,b\\,ar,b\\\\az", ModelUtil.toCommaSeparatedList(backslashStrings));
    }

    @Test
    void stringToCsv() {
        String[] plainStrings = new String[] { "foo", "bar", "baz" };
        assertArrayEquals(ModelUtil.fromCommaSeparatedList("foo,bar,baz"), plainStrings);

        String[] commaStrings = new String[] { "foo,", "bar", "b,az" };
        assertArrayEquals(ModelUtil.fromCommaSeparatedList("foo\\,,bar,b\\,az"), commaStrings);

        String[] backslashStrings = new String[] { "f\\oo", "b,ar", "b\\az" };
        assertArrayEquals(ModelUtil.fromCommaSeparatedList("f\\\\oo,b\\,ar,b\\\\az"), backslashStrings);
    }

    @Test
    void printDOM1() throws Exception {
        Document dom = documentBuilder.newDocument();
        dom.setXmlStandalone(true); // ROTFL

        Element fooEl = dom.createElement("foo");
        dom.appendChild(fooEl);

        Element barEl = dom.createElement("bar");
        barEl.setAttribute("baz", "123");
        fooEl.appendChild(barEl);

        barEl.setTextContent("abc");

        String xml = XMLUtil.documentToString(dom);

        assertEquals(documentToString(dom), xml);
    }

    @Test
    void printDOM2() throws Exception {
        Document dom = documentBuilder.newDocument();
        dom.setXmlStandalone(true); // ROTFL

        Element fooEl = dom.createElementNS("urn:foo-bar:baz", "foo");
        dom.appendChild(fooEl);

        Element barEl = dom.createElement("bar");
        barEl.setAttribute("baz", "123");
        fooEl.appendChild(barEl);

        barEl.setTextContent("abc");

        String xml = XMLUtil.documentToString(dom);

        assertEquals(documentToString(dom), xml);
    }

    @Test
    void printDOM3() throws Exception {
        Document dom = documentBuilder.newDocument();
        dom.setXmlStandalone(true); // ROTFL

        Element fooEl = dom.createElementNS("urn:foo-bar:baz", "foo");
        dom.appendChild(fooEl);

        Element barEl = dom.createElementNS("urn:foo-bar:abc", "bar");
        barEl.setAttribute("baz", "123");
        fooEl.appendChild(barEl);

        barEl.setTextContent("abc");

        String xml = XMLUtil.documentToString(dom);

        assertEquals(documentToString(dom), xml);
    }

    @Test
    void printDOM4() throws Exception {
        Document dom = documentBuilder.newDocument();
        dom.setXmlStandalone(true); // ROTFL

        Element fooEl = dom.createElement("foo");
        dom.appendChild(fooEl);

        Element barEl = dom.createElementNS("urn:foo-bar:baz", "bar");
        barEl.setAttribute("baz", "123");
        fooEl.appendChild(barEl);

        barEl.setTextContent("abc");

        String xml = XMLUtil.documentToString(dom);

        assertEquals(documentToString(dom), xml);
    }

    @Test
    void printDOM5() throws Exception {
        Document dom = documentBuilder.newDocument();
        dom.setXmlStandalone(true); // ROTFL

        Element fooEl = dom.createElement("foo");
        dom.appendChild(fooEl);

        Document dom2 = documentBuilder.newDocument();
        dom2.setXmlStandalone(true);

        Element barEl = dom2.createElementNS("urn:foo-bar:baz", "bar");
        barEl.setAttribute("baz", "123");
        dom2.appendChild(barEl);

        Element bazEl = dom2.createElement("baz");
        bazEl.setTextContent("baz");
        barEl.appendChild(bazEl);

        String dom2XML = XMLUtil.documentToString(dom2);
        Document dom2Reparsed = documentBuilder.parse(new InputSource(new StringReader(dom2XML)));
        fooEl.appendChild(dom.importNode(dom2Reparsed.getDocumentElement(), true));

        String xml = XMLUtil.documentToString(dom);

        // We can't really test that, the order of attributes is different
        assertEquals(documentToString(dom).length(), xml.length());
    }

    @Test
    void printDOM6() throws Exception {
        Document dom = documentBuilder.newDocument();
        dom.setXmlStandalone(true); // ROTFL

        Element fooEl = dom.createElement("foo");
        dom.appendChild(fooEl);

        Element barOneEl = dom.createElementNS("urn:same:space", "same:bar");
        barOneEl.setTextContent("One");
        fooEl.appendChild(barOneEl);

        Element barTwoEl = dom.createElementNS("urn:same:space", "same:bar");
        barTwoEl.setTextContent("Two");
        fooEl.appendChild(barTwoEl);

        String xml = XMLUtil.documentToString(dom);

        assertEquals(documentToString(dom), xml);
    }

    @Test
    void printDOM7() throws Exception {
        Document dom = documentBuilder.newDocument();
        dom.setXmlStandalone(true); // ROTFL

        Element fooEl = dom.createElement("foo");
        fooEl.setAttribute("bar", "baz");
        dom.appendChild(fooEl);

        String xml = XMLUtil.documentToString(dom);

        assertEquals(documentToString(dom), xml);
    }

    @Test
    @Disabled("XMLUtil declares prefixes on the elements that use them, not on their parent")
    void printDOM8() throws Exception {
        Document dom = documentBuilder.newDocument();
        dom.setXmlStandalone(true); // ROTFL

        Element fooEl = dom.createElementNS("urn:foo", "abc");
        dom.appendChild(fooEl);

        fooEl.setAttributeNS("http://www.w3.org/2000/xmlns/", "xmlns:bar", "urn:bar");

        Element barEl = dom.createElementNS("urn:bar", "bar:def");
        fooEl.appendChild(barEl);

        Element bar2El = dom.createElementNS("urn:bar", "bar:def2");
        fooEl.appendChild(bar2El);

        String xml = XMLUtil.documentToString(dom);
        System.out.println(xml);

        assertEquals(documentToString(dom), xml);
    }

    @Test
    void emptyContentIsPrintedWithStartAndEndTag() throws Exception {
        Document dom = documentBuilder.newDocument();
        Element fooEl = dom.createElement("foo");
        dom.appendChild(fooEl);
        XMLUtil.appendNewElement(dom, fooEl, "bar", "");
        XMLUtil.appendNewElement(dom, fooEl, "baz");

        assertEquals("<foo><bar></bar><baz/></foo>", XMLUtil.documentToFragmentString(dom));
    }

    @Test
    void textContentDoesNotIncludeNestedElements() {
        Document dom = documentBuilder.newDocument();
        Element fooEl = dom.createElement("foo");
        fooEl.appendChild(dom.createTextNode("a"));
        XMLUtil.appendNewElement(dom, fooEl, "bar", "b");
        fooEl.appendChild(dom.createCDATASection("c"));

        assertEquals("ac", XMLUtil.getTextContent(fooEl));
    }

    @Test
    void printDOMInvalidXMLChars() throws Exception {
        Document dom = documentBuilder.newDocument();

        Element fooEl = dom.createElement("foo");
        dom.appendChild(fooEl);

        Element barEl = XMLUtil.appendNewElement(dom, fooEl, "bar", "a\u0001b\u001Fc<&>\uFFFE\uD800");
        barEl.setAttribute("baz", "1\u00002\uFFFF3");

        // Parsing fails if the characters which are not allowed in XML 1.0 are printed as they are
        Document parsed = documentBuilder.parse(new InputSource(new StringReader(XMLUtil.documentToString(dom))));

        Element parsedBarEl = (Element) parsed.getDocumentElement().getFirstChild();
        assertEquals("a\uFFFDb\uFFFDc<&>\uFFFD\uFFFD", XMLUtil.getTextContent(parsedBarEl));
        assertEquals("1\uFFFD2\uFFFD3", parsedBarEl.getAttribute("baz"));
    }

    @Test
    void replaceInvalidXMLChars() {
        String valid = "a\tb\r\nc \uD83D\uDE00 \uFFFD";
        assertSame(valid, XMLUtil.replaceInvalidChars(valid));

        assertEquals("a\uFFFDb\uFFFDc\uFFFDd\uD83D\uDE00\uFFFD",
                XMLUtil.replaceInvalidChars("a\u0000b\u000Bc\uDE00d\uD83D\uDE00\uD83D"));
    }

    public static String documentToString(Document document) throws Exception {
        TransformerFactory transFactory = TransformerFactory.newInstance();
        Transformer transformer = transFactory.newTransformer();
        document.setXmlStandalone(true);
        transformer.setOutputProperty(OutputKeys.STANDALONE, "yes");
        transformer.setOutputProperty(OutputKeys.INDENT, "no");
        transformer.setOutputProperty(OutputKeys.ENCODING, "utf-8");
        StringWriter out = new StringWriter();
        transformer.transform(new DOMSource(document), new StreamResult(out));
        return out.toString();
    }

    @Test
    void parseTimeStrings() {
        assertEquals(11, ModelUtil.fromTimeString("00:00:11.123"));
        assertEquals(11, ModelUtil.fromTimeString("00:00:11"));
        assertEquals(71, ModelUtil.fromTimeString("00:01:11"));
        assertEquals(3671, ModelUtil.fromTimeString("01:01:11"));
    }

    @Test
    void parseInvalidTimeString() {
        assertThrows(IllegalArgumentException.class, () -> ModelUtil.fromTimeString("00-00:11.123"));
    }

    @Test
    void parseIPLiterals() throws Exception {
        assertEquals(InetAddress.getByAddress(new byte[] { (byte) 192, (byte) 168, 1, 10 }),
                URIUtil.parseIPLiteral("192.168.1.10"));
        assertEquals(InetAddress.getByAddress(new byte[4]), URIUtil.parseIPLiteral("0.0.0.0"));
        assertEquals(InetAddress.getByAddress(new byte[] { -1, -1, -1, -1 }),
                URIUtil.parseIPLiteral("255.255.255.255"));

        byte[] ipv6 = new byte[16];
        ipv6[0] = 0x20;
        ipv6[1] = 0x01;
        ipv6[2] = 0x0d;
        ipv6[3] = (byte) 0xb8;
        ipv6[15] = 0x10;
        for (String literal : new String[] { "[2001:db8::10]", "[2001:DB8:0:0:0:0:0:10]",
                "[2001:0db8:0000:0000:0000:0000:0000:0010]", "[2001:db8::0.0.0.16]", "[2001:db8::10%25eth0]" }) {
            assertEquals(InetAddress.getByAddress(ipv6), URIUtil.parseIPLiteral(literal), literal);
        }
        assertEquals(InetAddress.getByAddress(new byte[16]), URIUtil.parseIPLiteral("[::]"));
        // An IPv4-mapped IPv6 address is the IPv4 address, as for InetAddress
        assertEquals(InetAddress.getByAddress(new byte[] { (byte) 192, (byte) 168, 1, 10 }),
                URIUtil.parseIPLiteral("[::ffff:192.168.1.10]"));

        // Several of these would make InetAddress.getByName() query the name service on some platforms
        for (String notALiteral : new String[] { null, "", "device.example", "localhost", "deadbeef", "127.1",
                "2130706433", "0x7f.0.0.1", "0177.0.0.1", "192.168.001.010", "256.1.1.1", "300.1.1.1", "1.2.3",
                "1.2.3.4.5", "1.2.3.4:80", " 1.2.3.4", "::1", "[]", "[abc]", "[1.2.3.4]", "[:1::]", "[1::2::3]",
                "[1:2:3:4:5:6:7]", "[1:2:3:4:5:6:7:8:9]", "[1:2:3:4::5:6:7:8]", "[12345::]", "[::ffff:01.2.3.4]",
                "[fe80::1%]", "[::1]:80" }) {
            assertNull(URIUtil.parseIPLiteral(notALiteral), notALiteral);
        }
    }

    @Test
    void logStringsAreOnSingleLine() {
        assertEquals("a??b?c?d?e?f", ModelUtil.toLogString("a\r\nb\u001bc\u0085d\u009be\u2028f"));
        assertEquals("a??b?c?d?e?f", ModelUtil.toDiagnosticString("a\r\nb\u001bc\u0085d\u009be\u2028f"));
        assertEquals("null", ModelUtil.toLogString(null));
        assertEquals("K\u00fcche", ModelUtil.toLogString("K\u00fcche"));
        assertEquals("a".repeat(1024), ModelUtil.toLogString("a".repeat(1024)));
        assertEquals("a".repeat(1024) + "\u2026", ModelUtil.toLogString("a".repeat(1025)));
        assertEquals("a".repeat(80) + "\u2026", ModelUtil.toDiagnosticString("a".repeat(1025)));
    }
}
