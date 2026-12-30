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

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;

import org.w3c.dom.ls.LSInput;
import org.w3c.dom.ls.LSResourceResolver;
import org.xml.sax.EntityResolver;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.XMLReader;

/**
 * Prevents parsers of untrusted XML from resolving external entities.
 */
public final class XmlParserSecurity {

    private static final String DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl";

    private static final String LOAD_EXTERNAL_DTD = "http://apache.org/xml/features/nonvalidating/load-external-dtd";
    private static final String EXTERNAL_GENERAL_ENTITIES = "http://xml.org/sax/features/external-general-entities";
    private static final String EXTERNAL_PARAMETER_ENTITIES = "http://xml.org/sax/features/external-parameter-entities";

    public static final EntityResolver REJECT_EXTERNAL_ENTITIES = (publicId, systemId) -> {
        throw new SAXException("External XML entities are disabled");
    };

    private XmlParserSecurity() {
    }

    /**
     * Creates a namespace-aware factory whose builders refuse documents with a document type declaration. Callers must
     * also install the rejecting resolver on builders used to parse.
     */
    public static DocumentBuilderFactory newDocumentBuilderFactory() {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        // XInclude is disabled by default, including on providers that do not support toggling it.
        setFeature(factory, DISALLOW_DOCTYPE, true);
        setFeature(factory, LOAD_EXTERNAL_DTD, false);
        setFeature(factory, EXTERNAL_GENERAL_ENTITIES, false);
        setFeature(factory, EXTERNAL_PARAMETER_ENTITIES, false);
        return isDoctypeDisallowed(factory) ? factory : new DoctypeRejectingDocumentBuilderFactory(factory);
    }

    private static boolean isDoctypeDisallowed(DocumentBuilderFactory factory) {
        try {
            return factory.getFeature(DISALLOW_DOCTYPE);
        } catch (ParserConfigurationException e) {
            return false;
        }
    }

    private static void setFeature(DocumentBuilderFactory factory, String feature, boolean enabled) {
        try {
            factory.setFeature(feature, enabled);
        } catch (ParserConfigurationException ignored) {
            // Some providers, such as Android's, do not expose the parser feature. The resolver still rejects access,
            // and the builders refuse the declaration without the feature.
        }
    }

    public static void configure(XMLReader reader) {
        reader.setEntityResolver(REJECT_EXTERNAL_ENTITIES);
        setFeature(reader, DISALLOW_DOCTYPE, true);
        setFeature(reader, LOAD_EXTERNAL_DTD, false);
        setFeature(reader, EXTERNAL_GENERAL_ENTITIES, false);
        setFeature(reader, EXTERNAL_PARAMETER_ENTITIES, false);
    }

    private static void setFeature(XMLReader reader, String feature, boolean enabled) {
        try {
            reader.setFeature(feature, enabled);
        } catch (SAXNotRecognizedException | SAXNotSupportedException ignored) {
            // The resolver still rejects access on providers without the parser feature.
        }
    }

    /**
     * Returns a reader that refuses documents with a document type declaration, which is the given one when it was
     * configured to do so.
     */
    static XMLReader rejectDoctype(XMLReader reader) {
        return isDoctypeDisallowed(reader) ? reader : new DoctypeRejectingFilter(reader);
    }

    private static boolean isDoctypeDisallowed(XMLReader reader) {
        try {
            // Android's reader ignores features it does not support when they are set, so this has to be checked
            return reader.getFeature(DISALLOW_DOCTYPE);
        } catch (SAXNotRecognizedException | SAXNotSupportedException e) {
            return false;
        }
    }

    /**
     * Applies the JAXP 1.5 access restrictions where the provider knows them. The builders must still use the
     * rejecting resolver, which also protects providers that do not, such as Android's or standalone Xerces.
     */
    static void restrictExternalAccess(DocumentBuilderFactory factory) {
        setAttribute(factory, XMLConstants.ACCESS_EXTERNAL_DTD);
        setAttribute(factory, XMLConstants.ACCESS_EXTERNAL_SCHEMA);
    }

    private static void setAttribute(DocumentBuilderFactory factory, String attribute) {
        try {
            factory.setAttribute(attribute, "");
        } catch (IllegalArgumentException ignored) {
            // The resolver still rejects access on providers without the JAXP 1.5 attribute.
        }
    }

    /**
     * Lets the factory read only what the given resolver provides. This does not rely on the JAXP 1.5 access
     * restrictions, which are applied in addition where the provider knows them.
     */
    static void restrictExternalAccess(SchemaFactory factory, LSResourceResolver localResources) {
        setProperty(factory, XMLConstants.ACCESS_EXTERNAL_DTD);
        setProperty(factory, XMLConstants.ACCESS_EXTERNAL_SCHEMA);
        factory.setResourceResolver(new LocalResourceResolver(localResources));
    }

    private static void setProperty(SchemaFactory factory, String property) {
        try {
            factory.setProperty(property, "");
        } catch (SAXNotRecognizedException | SAXNotSupportedException ignored) {
            // The resolver still rejects access on providers without the JAXP 1.5 property, such as standalone Xerces.
        }
    }

    /**
     * Keeps the validator from reading anything but the validated source. This does not rely on the JAXP 1.5 access
     * restrictions, which are applied in addition where the provider knows them.
     */
    static void restrictExternalAccess(Validator validator) {
        setProperty(validator, XMLConstants.ACCESS_EXTERNAL_DTD);
        setProperty(validator, XMLConstants.ACCESS_EXTERNAL_SCHEMA);
        validator.setResourceResolver(new LocalResourceResolver(null));
    }

    private static void setProperty(Validator validator, String property) {
        try {
            validator.setProperty(property, "");
        } catch (SAXNotRecognizedException | SAXNotSupportedException ignored) {
            // The resolver still rejects access on providers without the JAXP 1.5 property, such as standalone Xerces.
        }
    }

    /**
     * Refuses every resource the optional local resolver does not provide, instead of letting the provider fetch it.
     */
    private static final class LocalResourceResolver implements LSResourceResolver {

        private final LSResourceResolver localResources;

        LocalResourceResolver(LSResourceResolver localResources) {
            this.localResources = localResources;
        }

        @Override
        public LSInput resolveResource(String type, String namespaceURI, String publicId, String systemId,
                String baseURI) {
            LSInput input = localResources != null
                    ? localResources.resolveResource(type, namespaceURI, publicId, systemId, baseURI)
                    : null;
            if (input == null && systemId != null) {
                throw new IllegalStateException("External XML resources are disabled: " + systemId);
            }
            // Without a system identifier there is no location the provider could fetch
            return input;
        }
    }
}
