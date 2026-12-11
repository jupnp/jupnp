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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.jupnp.support.model.DIDLContent;
import org.jupnp.support.model.DescMeta;
import org.jupnp.xml.ParserException;
import org.w3c.dom.Document;
import org.w3c.dom.Node;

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
}
