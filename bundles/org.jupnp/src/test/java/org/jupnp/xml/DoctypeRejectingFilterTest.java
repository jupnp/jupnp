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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.FilterReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.Attributes;
import org.xml.sax.DTDHandler;
import org.xml.sax.EntityResolver;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;
import org.xml.sax.helpers.XMLFilterImpl;

/**
 * Parsers that cannot be configured to refuse a document type declaration, such as Android's, must not get to see one.
 */
class DoctypeRejectingFilterTest {

    private static final String SAX_DRIVER = "org.xml.sax.driver";

    private static final String DOCTYPE = "<!DOCTYPE root>";
    private static final String ROOT = "<root>text \u00E4</root>";

    private final RecordingHandler handler = new RecordingHandler();

    private String replacedDriver;

    @TempDir
    Path directory;

    @BeforeEach
    void useAndroidReader() {
        replacedDriver = System.setProperty(SAX_DRIVER, AndroidXMLReader.class.getName());
    }

    @AfterEach
    void restoreReader() {
        if (replacedDriver == null) {
            System.clearProperty(SAX_DRIVER);
        } else {
            System.setProperty(SAX_DRIVER, replacedDriver);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "", " \r\n\t", "<?xml version=\"1.0\"?>", "<?xml version=\"1.0\"?>\n<!-- comment -->\n",
            "<!---->", "<!-- <!DOCTYPE root> -->", "<!-- - > -> <a> -->", "<!---><a>-->", "<?target?>",
            "<?target <!DOCTYPE root> ?>", "<?target ? > <a> ??>",
            "<?xml version='1.0' encoding=\"UTF-8\" standalone = 'yes' ?>", "<?xml-target \"?><?x '<a>\" ?>",
            "<?xm \"?>" })
    void parsesDocumentWithoutDoctype(String prolog) throws Exception {
        parse(prolog + ROOT);
        assertEquals("root", handler.elements.toString());
        assertEquals("text \u00E4", handler.text.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = { "", " \r\n\t", "<?xml version=\"1.0\"?>", "<?xml version=\"1.0\"?>\n<!-- comment -->\n",
            "<!---->", "<!-- - > -> <a> -->", "<!---><a>-->", "<?target?>", "<?target ? > <a> ??>",
            "<?xml version=\"1.0\" encoding=\"?><x\" ?>", "<?xml version='1.0' encoding='?><x' ?>",
            "<?xml\tversion=\"1.0\"\nencoding=\"'?><x\"?>", "<?xml-target \"?>" })
    void rejectsDoctypeInProlog(String prolog) throws Exception {
        assertRejected(prolog + DOCTYPE + ROOT);
        assertRejected(prolog + "<!DOCTYPE root [<!ELEMENT root ANY>]>" + ROOT);
        assertRejected(prolog + "<!DOCTYPE root SYSTEM \"root.dtd\" [<!-- comment -->]>" + ROOT);
    }

    @Test
    void acceptsMarkupInRootElement() throws Exception {
        parse("<root><!-- <!DOCTYPE root> --><![CDATA[<!DOCTYPE root>]]><?target <!DOCTYPE root>?></root>");
        assertEquals("<!DOCTYPE root>", handler.text.toString());
    }

    @Test
    void parsesNextDocumentAfterRejectedOne() throws Exception {
        SAXParser parser = new SAXParser(handler);
        assertThrows(ParserException.class,
                () -> parser.parse(new InputSource(new StringReader("<!-- -->" + DOCTYPE + ROOT))));
        parser.parse(new InputSource(new StringReader(ROOT)));
        parser.parse(new InputSource(new StringReader(ROOT)));
        assertEquals("rootroot", handler.elements.toString());
    }

    @ParameterizedTest
    @CsvSource({ "UTF-8,", "ISO-8859-1,", "UTF-16,", "UTF-16BE,", "UTF-16LE,", "UTF-8,UTF-8", "ISO-8859-1,ISO-8859-1",
            "UTF-16,UTF-16" })
    void readsByteStream(String charset, String externalEncoding) throws Exception {
        String declaration = "<?xml version=\"1.0\" encoding=\"" + charset + "\"?>";

        new SAXParser(handler).parse(byteSource(declaration + ROOT, charset, externalEncoding));
        assertEquals("text \u00E4", handler.text.toString());

        assertThrows(ParserException.class, () -> new SAXParser(handler)
                .parse(byteSource(declaration + DOCTYPE + ROOT, charset, externalEncoding)));
        assertEquals("root", handler.elements.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = { "UTF-8", "UTF-16BE", "UTF-16LE" })
    void readsByteStreamWithByteOrderMark(String charset) throws Exception {
        new SAXParser(handler).parse(byteSource("\uFEFF" + ROOT, charset, null));
        assertEquals("text \u00E4", handler.text.toString());

        assertThrows(ParserException.class,
                () -> new SAXParser(handler).parse(byteSource("\uFEFF" + DOCTYPE + ROOT, charset, null)));
        assertEquals("root", handler.elements.toString());
    }

    @Test
    void readsSystemId() throws Exception {
        Path accepted = Files.writeString(directory.resolve("accepted.xml"), ROOT);
        Path rejected = Files.writeString(directory.resolve("rejected.xml"), DOCTYPE + ROOT);

        new SAXParser(handler).parse(new InputSource(accepted.toUri().toString()));
        assertEquals("text \u00E4", handler.text.toString());

        assertThrows(ParserException.class,
                () -> new SAXParser(handler).parse(new InputSource(rejected.toUri().toString())));
        assertEquals("root", handler.elements.toString());
    }

    @Test
    void keepsReaderRefusingDoctype() throws Exception {
        XMLReader reader = SAXParserFactory.newDefaultInstance().newSAXParser().getXMLReader();
        XmlParserSecurity.configure(reader);
        assertSame(reader, XmlParserSecurity.rejectDoctype(reader));
    }

    private void parse(String xml) throws ParserException {
        new SAXParser(handler).parse(new InputSource(new StringReader(xml)));
    }

    private void assertRejected(String xml) {
        // The reader itself accepts the document
        assertDoesNotThrow(() -> {
            AndroidXMLReader reader = new AndroidXMLReader();
            XmlParserSecurity.configure(reader);
            reader.parse(new InputSource(new StringReader(xml)));
        });
        assertThrows(ParserException.class, () -> parse(xml));
        assertThrows(ParserException.class,
                () -> new SAXParser(handler).parse(new InputSource(new SingleCharacterReader(xml))));
        assertEquals("", handler.elements.toString());
    }

    private static InputSource byteSource(String xml, String charset, String externalEncoding) {
        InputSource source = new InputSource(new ByteArrayInputStream(xml.getBytes(Charset.forName(charset))));
        source.setEncoding(externalEncoding);
        return source;
    }

    private static class RecordingHandler extends DefaultHandler {

        final StringBuilder elements = new StringBuilder();
        final StringBuilder text = new StringBuilder();

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            elements.append(localName);
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            text.append(ch, start, length);
        }
    }

    private static class SingleCharacterReader extends FilterReader {

        SingleCharacterReader(String text) {
            super(new StringReader(text));
        }

        @Override
        public int read(char[] buffer, int offset, int length) throws IOException {
            return super.read(buffer, offset, Math.min(length, 1));
        }
    }

    /**
     * Behaves like <code>org.xmlpull.v1.sax2.Driver</code>, the reader of Android: it ignores unsupported features and
     * the handlers that would report a document type declaration.
     */
    public static class AndroidXMLReader extends XMLFilterImpl {

        public AndroidXMLReader() throws ParserConfigurationException, SAXException {
            super(createReader());
        }

        private static XMLReader createReader() throws ParserConfigurationException, SAXException {
            SAXParserFactory factory = SAXParserFactory.newDefaultInstance();
            factory.setNamespaceAware(true);
            return factory.newSAXParser().getXMLReader();
        }

        @Override
        public void setFeature(String name, boolean value) {
        }

        @Override
        public boolean getFeature(String name) {
            return false;
        }

        @Override
        public void setProperty(String name, Object value) throws SAXNotSupportedException {
            throw new SAXNotSupportedException(name);
        }

        @Override
        public void setDTDHandler(DTDHandler handler) {
        }

        @Override
        public void setEntityResolver(EntityResolver resolver) {
        }

        @Override
        public InputSource resolveEntity(String publicId, String systemId) {
            // External entities are not read
            return new InputSource(new StringReader(""));
        }
    }
}
