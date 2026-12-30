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
package org.jupnp.support.contentdirectory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.jupnp.support.model.DIDLContent;
import org.jupnp.support.model.DIDLObject;
import org.jupnp.support.model.DescMeta;
import org.jupnp.support.model.item.Item;
import org.jupnp.xml.ParserException;
import org.jupnp.xml.SAXParser;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

class DIDLParserTest {

    private static String descWithNestedElements(int depth) {
        return "<DIDL-Lite xmlns=\"" + DIDLContent.NAMESPACE_URI + "\">"
                + "<desc id=\"vendor\" nameSpace=\"urn:example:vendor\">" + "<a xmlns=\"urn:example:vendor\">"
                + "<b>".repeat(depth - 1) + "text" + "</b>".repeat(depth - 1) + "</a><a xmlns=\"urn:example:vendor\"/>"
                + "</desc></DIDL-Lite>";
    }

    @Test
    void parsesDescMetadataUpToMaximumDepth() throws Exception {
        final DIDLParser parser = new DIDLParser();

        final DIDLContent content = parser.parse(descWithNestedElements(DIDLParser.DescMetaHandler.MAX_DEPTH));

        assertEquals(1, content.getDescMetadata().size());
        final DescMeta<?> descMeta = content.getDescMetadata().get(0);
        Node node = ((Document) descMeta.getMetadata()).getDocumentElement();
        assertEquals(2, node.getChildNodes().getLength());
        for (int i = 0; i < DIDLParser.DescMetaHandler.MAX_DEPTH; i++) {
            node = node.getFirstChild();
            assertEquals(Node.ELEMENT_NODE, node.getNodeType());
        }
        assertEquals("text", node.getTextContent());
        assertTrue(parser.generate(content).contains("<b>text</b>"));
    }

    @Test
    void rejectsDescMetadataBeyondMaximumDepth() {
        final String xml = descWithNestedElements(DIDLParser.DescMetaHandler.MAX_DEPTH + 1);

        assertThrows(ParserException.class, () -> new DIDLParser().parse(xml));
    }

    @Test
    void copiesAttributesOfDescMetadata() throws Exception {
        final DIDLContent content = new DIDLParser().parse("<DIDL-Lite xmlns=\"" + DIDLContent.NAMESPACE_URI + "\">"
                + "<desc id=\"vendor\" nameSpace=\"urn:example:vendor\">"
                + "<v:a xmlns:v=\"urn:example:vendor\" a0=\"v0\" a1=\"v1\"/></desc></DIDL-Lite>");

        final Document metadata = (Document) content.getDescMetadata().get(0).getMetadata();
        final Node element = metadata.getDocumentElement().getFirstChild();
        assertEquals("v0", element.getAttributes().getNamedItem("a0").getNodeValue());
        assertEquals("v1", element.getAttributes().getNamedItem("a1").getNodeValue());
    }

    /**
     * Calls the handler and not the parser: the XML parser of the JDK has a limit of its own, which depends on the
     * version of Java.
     */
    @Test
    void limitsAttributesOfDescMetadata() throws Exception {
        final DIDLContent content = new DIDLContent();
        final DescMeta<Document> desc = new DescMeta<>();
        final DIDLParser.DescMetaHandler handler = new DIDLParser.DescMetaHandler(desc,
                new SAXParser.Handler<>(content));
        final AttributesImpl attributes = new AttributesImpl();
        for (int i = 0; i < DIDLParser.DescMetaHandler.MAX_ATTRIBUTES; i++) {
            attributes.addAttribute("", "a" + i, "a" + i, "CDATA", "v" + i);
        }

        handler.startElement("urn:example:vendor", "a", "v:a", attributes);
        final Node element = desc.getMetadata().getDocumentElement().getFirstChild();
        assertEquals(DIDLParser.DescMetaHandler.MAX_ATTRIBUTES, element.getAttributes().getLength());
        handler.endElement("urn:example:vendor", "a", "v:a");

        attributes.addAttribute("", "other", "other", "CDATA", "value");
        assertThrows(SAXException.class, () -> handler.startElement("urn:example:vendor", "a", "v:a", attributes));
    }

    @Test
    void albumArtUriHasItsProfileId() throws Exception {
        final DIDLObject.Property<URI>[] uris = parseAlbumArt(
                "<upnp:albumArtURI dlna:profileID=\"JPEG_TN\">http://127.0.0.1/a.jpg</upnp:albumArtURI>"
                        + "<upnp:albumArtURI>http://127.0.0.1/b.jpg</upnp:albumArtURI>");

        assertEquals(2, uris.length);
        assertEquals(URI.create("http://127.0.0.1/a.jpg"), uris[0].getValue());
        assertEquals("JPEG_TN", uris[0].getAttribute("profileID").getValue().getValue());
        assertEquals(URI.create("http://127.0.0.1/b.jpg"), uris[1].getValue());
        assertNull(uris[1].getAttribute("profileID"));
    }

    @Test
    void enclosingAlbumArtUriDoesNotRepeatAttributesOfNestedOne() throws Exception {
        final DIDLObject.Property<URI>[] uris = parseAlbumArt("<upnp:albumArtURI><upnp:albumArtURI>"
                + "<upnp:albumArtURI dlna:profileID=\"JPEG_TN\">http://127.0.0.1/a.jpg</upnp:albumArtURI>"
                + "</upnp:albumArtURI></upnp:albumArtURI>");

        assertEquals(3, uris.length);
        assertEquals("JPEG_TN", uris[0].getAttribute("profileID").getValue().getValue());
        assertNull(uris[1].getAttribute("profileID"));
        assertNull(uris[2].getAttribute("profileID"));
    }

    private static DIDLObject.Property<URI>[] parseAlbumArt(String properties) throws Exception {
        final DIDLContent content = new DIDLParser().parse("<DIDL-Lite xmlns=\"" + DIDLContent.NAMESPACE_URI
                + "\" xmlns:dc=\"" + DIDLObject.Property.DC.NAMESPACE.URI + "\" xmlns:upnp=\""
                + DIDLObject.Property.UPNP.NAMESPACE.URI + "\" xmlns:dlna=\"" + DIDLObject.Property.DLNA.NAMESPACE.URI
                + "\"><item id=\"1\" parentID=\"0\" restricted=\"1\"><dc:title>Title</dc:title>"
                + "<upnp:class>object.item</upnp:class>" + properties + "</item></DIDL-Lite>");
        return content.getItems().get(0).getProperties(DIDLObject.Property.UPNP.ALBUM_ART_URI.class);
    }

    @Test
    void prologIsOnlyOmittedWhenRequested() throws Exception {
        DIDLParser parser = new DIDLParser();
        Document document = parser.buildDOM(contentWithItem("1"), false);

        for (int i = 0; i < 2; i++) {
            assertTrue(parser.documentToString(document, true).startsWith("<DIDL-Lite "));
            assertTrue(parser.documentToString(document, false).startsWith("<?xml "));
        }
    }

    @Test
    void contentIsGeneratedConcurrently() throws Exception {
        int threads = 8;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String id = "item-" + i;
                results.add(executor.submit(() -> {
                    DIDLParser parser = new DIDLParser();
                    barrier.await(10, TimeUnit.SECONDS);
                    for (int j = 0; j < 50; j++) {
                        DIDLContent content = parser.parse(parser.generate(contentWithItem(id)));
                        assertEquals(1, content.getItems().size());
                        assertEquals(id, content.getItems().get(0).getId());
                        assertEquals("Title of " + id, content.getItems().get(0).getTitle());
                    }
                    return null;
                }));
            }
            for (Future<?> result : results) {
                result.get(30, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static DIDLContent contentWithItem(String id) {
        Item item = new Item(id, "0", "Title of " + id, "Creator", new DIDLObject.Class("object.item"));
        return new DIDLContent().addItem(item);
    }
}
