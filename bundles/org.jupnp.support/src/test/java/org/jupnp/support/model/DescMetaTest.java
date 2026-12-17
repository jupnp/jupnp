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
package org.jupnp.support.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

class DescMetaTest {

    @Test
    void metadataDocumentsAreIndependent() {
        Document first = new DescMeta<Document>().createMetadataDocument();
        first.getDocumentElement().appendChild(first.createElement("foo"));
        Document second = new DescMeta<Document>().createMetadataDocument();

        assertNotSame(first, second);
        Element root = second.getDocumentElement();
        assertEquals("desc-wrapper", root.getLocalName());
        assertEquals(DIDLContent.DESC_WRAPPER_NAMESPACE_URI, root.getNamespaceURI());
        assertFalse(root.hasChildNodes());
    }
}
