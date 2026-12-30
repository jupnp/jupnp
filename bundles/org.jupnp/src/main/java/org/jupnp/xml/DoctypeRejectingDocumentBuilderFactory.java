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

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.validation.Schema;

import org.jupnp.xml.DoctypeRejectingInputSource.DoctypeException;
import org.w3c.dom.DOMImplementation;
import org.w3c.dom.Document;
import org.xml.sax.EntityResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * Creates builders that refuse documents with a document type declaration for factories that cannot be configured to do
 * so. Everything else is left to the given factory and its builders.
 */
final class DoctypeRejectingDocumentBuilderFactory extends DocumentBuilderFactory {

    private final DocumentBuilderFactory factory;

    DoctypeRejectingDocumentBuilderFactory(DocumentBuilderFactory factory) {
        this.factory = factory;
    }

    @Override
    public DocumentBuilder newDocumentBuilder() throws ParserConfigurationException {
        return new DoctypeRejectingDocumentBuilder(factory.newDocumentBuilder());
    }

    @Override
    public void setNamespaceAware(boolean awareness) {
        factory.setNamespaceAware(awareness);
    }

    @Override
    public boolean isNamespaceAware() {
        return factory.isNamespaceAware();
    }

    @Override
    public void setValidating(boolean validating) {
        factory.setValidating(validating);
    }

    @Override
    public boolean isValidating() {
        return factory.isValidating();
    }

    @Override
    public void setIgnoringElementContentWhitespace(boolean whitespace) {
        factory.setIgnoringElementContentWhitespace(whitespace);
    }

    @Override
    public boolean isIgnoringElementContentWhitespace() {
        return factory.isIgnoringElementContentWhitespace();
    }

    @Override
    public void setExpandEntityReferences(boolean expandEntityRef) {
        factory.setExpandEntityReferences(expandEntityRef);
    }

    @Override
    public boolean isExpandEntityReferences() {
        return factory.isExpandEntityReferences();
    }

    @Override
    public void setIgnoringComments(boolean ignoreComments) {
        factory.setIgnoringComments(ignoreComments);
    }

    @Override
    public boolean isIgnoringComments() {
        return factory.isIgnoringComments();
    }

    @Override
    public void setCoalescing(boolean coalescing) {
        factory.setCoalescing(coalescing);
    }

    @Override
    public boolean isCoalescing() {
        return factory.isCoalescing();
    }

    @Override
    public void setXIncludeAware(boolean state) {
        factory.setXIncludeAware(state);
    }

    @Override
    public boolean isXIncludeAware() {
        return factory.isXIncludeAware();
    }

    @Override
    public void setSchema(Schema schema) {
        factory.setSchema(schema);
    }

    @Override
    public Schema getSchema() {
        return factory.getSchema();
    }

    @Override
    public void setAttribute(String name, Object value) {
        factory.setAttribute(name, value);
    }

    @Override
    public Object getAttribute(String name) {
        return factory.getAttribute(name);
    }

    @Override
    public void setFeature(String name, boolean value) throws ParserConfigurationException {
        factory.setFeature(name, value);
    }

    @Override
    public boolean getFeature(String name) throws ParserConfigurationException {
        return factory.getFeature(name);
    }

    /**
     * The inherited methods for other kinds of input all use {@link #parse(InputSource)}.
     */
    private static final class DoctypeRejectingDocumentBuilder extends DocumentBuilder {

        private final DocumentBuilder builder;

        DoctypeRejectingDocumentBuilder(DocumentBuilder builder) {
            this.builder = builder;
        }

        @Override
        public Document parse(InputSource input) throws SAXException, IOException {
            if (input == null) {
                throw new IllegalArgumentException("InputSource cannot be null");
            }
            try (DoctypeRejectingInputSource checkedInput = new DoctypeRejectingInputSource(input)) {
                return builder.parse(checkedInput);
            } catch (DoctypeException e) {
                throw new SAXException(e);
            }
        }

        @Override
        public Document newDocument() {
            return builder.newDocument();
        }

        @Override
        public DOMImplementation getDOMImplementation() {
            return builder.getDOMImplementation();
        }

        @Override
        public void setEntityResolver(EntityResolver resolver) {
            builder.setEntityResolver(resolver);
        }

        @Override
        public void setErrorHandler(ErrorHandler handler) {
            builder.setErrorHandler(handler);
        }

        @Override
        public boolean isNamespaceAware() {
            return builder.isNamespaceAware();
        }

        @Override
        public boolean isValidating() {
            return builder.isValidating();
        }

        @Override
        public boolean isXIncludeAware() {
            return builder.isXIncludeAware();
        }

        @Override
        public Schema getSchema() {
            return builder.getSchema();
        }

        @Override
        public void reset() {
            builder.reset();
        }
    }
}
