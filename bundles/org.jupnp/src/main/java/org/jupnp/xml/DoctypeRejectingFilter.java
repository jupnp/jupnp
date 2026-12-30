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

import java.io.IOException;

import org.jupnp.xml.DoctypeRejectingInputSource.DoctypeException;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.XMLFilterImpl;

/**
 * Refuses documents with a document type declaration for readers that cannot be configured to do so.
 */
final class DoctypeRejectingFilter extends XMLFilterImpl {

    DoctypeRejectingFilter(XMLReader parent) {
        super(parent);
        // The filter replaces the resolver of its parent
        setEntityResolver(XmlParserSecurity.REJECT_EXTERNAL_ENTITIES);
    }

    @Override
    public void parse(InputSource input) throws SAXException, IOException {
        try (DoctypeRejectingInputSource checkedInput = new DoctypeRejectingInputSource(input)) {
            super.parse(checkedInput);
        } catch (DoctypeException e) {
            throw new SAXException(e);
        }
    }
}
