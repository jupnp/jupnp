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

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.ErrorListener;
import javax.xml.transform.Result;
import javax.xml.transform.Source;
import javax.xml.transform.Templates;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.URIResolver;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import javax.xml.validation.ValidatorHandler;
import javax.xml.xpath.XPath;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.ls.LSResourceResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;

/**
 * JAXP providers that do not know the JAXP 1.5 access restrictions, such as Android's or standalone Xerces and Xalan,
 * must keep working and must still not read external resources.
 */
class XmlProviderCompatibilityTest {

    private static final String TRANSFORMER_FACTORY = "javax.xml.transform.TransformerFactory";
    private static final String DOCUMENT_BUILDER_FACTORY = "javax.xml.parsers.DocumentBuilderFactory";
    private static final String SCHEMA_FACTORY = "javax.xml.validation.SchemaFactory:"
            + XMLConstants.W3C_XML_SCHEMA_NS_URI;

    private static final String VALID_TEXT = "content of a local file";

    // Only accepts a root element with the content of the local file
    private static final String SCHEMA_START = "<xs:schema xmlns:xs=\"http://www.w3.org/2001/XMLSchema\">";
    private static final String SCHEMA_END = "<xs:element name=\"root\"><xs:simpleType><xs:restriction base=\"xs:string\">"
            + "<xs:enumeration value=\"" + VALID_TEXT + "\"/>"
            + "</xs:restriction></xs:simpleType></xs:element></xs:schema>";
    private static final String SCHEMA = SCHEMA_START + SCHEMA_END;

    private static final String VALID_DOCUMENT = "<root>" + VALID_TEXT + "</root>";
    private static final String INVALID_DOCUMENT = "<root>text</root>";

    private final Map<String, String> replacedProviders = new HashMap<>();

    @TempDir
    Path directory;

    @AfterEach
    void restoreProviders() {
        for (Map.Entry<String, String> provider : replacedProviders.entrySet()) {
            if (provider.getValue() == null) {
                System.clearProperty(provider.getKey());
            } else {
                System.setProperty(provider.getKey(), provider.getValue());
            }
        }
    }

    @Test
    void printsDocumentWithTransformerFactoryRejectingRestriction() throws Exception {
        useProvider(TRANSFORMER_FACTORY, UnawareTransformerFactory.class);
        TestParser parser = new TestParser();
        Document document = parser.createDocument().getW3CDocument();
        document.appendChild(document.createElement("root"));

        assertEquals("<root/>", parser.print(document, 0, false));
        assertDoesNotThrow(() -> parser.printHTML(document));
    }

    @Test
    void doesNotParseSourceWithTransformerFactoryRejectingRestriction() {
        useProvider(TRANSFORMER_FACTORY, UnawareTransformerFactory.class);
        TestParser parser = new TestParser();

        assertThrows(ParserException.class, () -> parser.print("<root/>", 0, false));
        assertThrows(ParserException.class, () -> parser.createTransformer("xml", 0, false));
    }

    @Test
    void saxParserValidatesWithSchemaFactoryRejectingRestriction() {
        useProvider(SCHEMA_FACTORY, UnawareSchemaFactory.class);
        SAXParser parser = new SAXParser() {
            @Override
            protected Source[] getSchemaSources() {
                return new Source[] { schemaSource(SCHEMA) };
            }
        };

        assertDoesNotThrow(() -> parser.parse(new InputSource(new StringReader(VALID_DOCUMENT))));
        assertThrows(ParserException.class, () -> parser.parse(new InputSource(new StringReader(INVALID_DOCUMENT))));
    }

    @Test
    void domParserValidatesWithFactoriesRejectingRestriction() {
        useProvider(SCHEMA_FACTORY, UnawareSchemaFactory.class);
        useProvider(DOCUMENT_BUILDER_FACTORY, UnawareDocumentBuilderFactory.class);
        TestParser parser = new TestParser(schemaSource(SCHEMA));

        assertDoesNotThrow(() -> parser.parse(VALID_DOCUMENT, true));
        assertThrows(ParserException.class, () -> parser.parse(INVALID_DOCUMENT, true));
        assertThrows(ParserException.class, () -> parser.parse(entityDocument(), true));
    }

    @Test
    void schemaFactoryRejectingRestrictionReadsCatalogOnly() throws Exception {
        useProvider(SCHEMA_FACTORY, UnawareSchemaFactory.class);
        Path external = Files.writeString(directory.resolve("external.xsd"),
                "<xs:schema xmlns:xs=\"http://www.w3.org/2001/XMLSchema\" targetNamespace=\"urn:test:external\"/>");

        assertDoesNotThrow(
                () -> new TestParser(schemaSource(SCHEMA_START + "<xs:import namespace=\"" + XMLConstants.XML_NS_URI
                        + "\" schemaLocation=\"" + DOM.XML_SCHEMA_NAMESPACE + "\"/>" + SCHEMA_END)).getSchema());

        String externalImport = "<xs:import namespace=\"urn:test:external\" schemaLocation=\"" + external.toUri()
                + "\"/>";
        assertThrows(RuntimeException.class,
                () -> new TestParser(schemaSource(SCHEMA_START + externalImport + SCHEMA_END)).getSchema());
        assertThrows(RuntimeException.class, () -> new SAXParser() {
            @Override
            protected Source[] getSchemaSources() {
                return new Source[] { schemaSource(SCHEMA_START + externalImport + SCHEMA_END) };
            }
        });
    }

    @Test
    void validatorRejectingRestrictionReadsValidatedSourceOnly() throws Exception {
        useProvider(SCHEMA_FACTORY, UnawareValidatorSchemaFactory.class);
        TestParser parser = new TestParser(schemaSource(SCHEMA));
        Path document = Files.writeString(directory.resolve("document.xml"), VALID_DOCUMENT);

        assertDoesNotThrow(() -> parser.validate(VALID_DOCUMENT));
        assertDoesNotThrow(() -> parser.validate(document.toUri().toURL()));
        assertThrows(ParserException.class, () -> parser.validate(INVALID_DOCUMENT));
        // Valid if the validator reads the local file
        assertThrows(ParserException.class, () -> parser.validate(entityDocument()));
    }

    private String entityDocument() throws IOException {
        Path file = Files.writeString(directory.resolve("file.txt"), VALID_TEXT);
        return "<!DOCTYPE root [<!ENTITY file SYSTEM \"" + file.toUri() + "\">]><root>&file;</root>";
    }

    private static Source schemaSource(String schema) {
        return new StreamSource(new StringReader(schema));
    }

    private void useProvider(String property, Class<?> provider) {
        String replaced = System.setProperty(property, provider.getName());
        if (!replacedProviders.containsKey(property)) {
            replacedProviders.put(property, replaced);
        }
    }

    private static boolean isAccessRestriction(String name) {
        return XMLConstants.ACCESS_EXTERNAL_DTD.equals(name) || XMLConstants.ACCESS_EXTERNAL_SCHEMA.equals(name)
                || XMLConstants.ACCESS_EXTERNAL_STYLESHEET.equals(name);
    }

    /**
     * Behaves like the transformer factories of Android and Xalan.
     */
    public static class UnawareTransformerFactory extends TransformerFactory {

        private final TransformerFactory delegate = TransformerFactory.newDefaultInstance();

        @Override
        public void setAttribute(String name, Object value) {
            if (isAccessRestriction(name)) {
                throw new IllegalArgumentException("Not supported: " + name);
            }
            delegate.setAttribute(name, value);
        }

        @Override
        public Object getAttribute(String name) {
            return delegate.getAttribute(name);
        }

        @Override
        public Transformer newTransformer(Source source) throws TransformerConfigurationException {
            return delegate.newTransformer(source);
        }

        @Override
        public Transformer newTransformer() throws TransformerConfigurationException {
            return delegate.newTransformer();
        }

        @Override
        public Templates newTemplates(Source source) throws TransformerConfigurationException {
            return delegate.newTemplates(source);
        }

        @Override
        public Source getAssociatedStylesheet(Source source, String media, String title, String charset)
                throws TransformerConfigurationException {
            return delegate.getAssociatedStylesheet(source, media, title, charset);
        }

        @Override
        public void setURIResolver(URIResolver resolver) {
            delegate.setURIResolver(resolver);
        }

        @Override
        public URIResolver getURIResolver() {
            return delegate.getURIResolver();
        }

        @Override
        public void setFeature(String name, boolean value) throws TransformerConfigurationException {
            delegate.setFeature(name, value);
        }

        @Override
        public boolean getFeature(String name) {
            return delegate.getFeature(name);
        }

        @Override
        public void setErrorListener(ErrorListener listener) {
            delegate.setErrorListener(listener);
        }

        @Override
        public ErrorListener getErrorListener() {
            return delegate.getErrorListener();
        }
    }

    /**
     * Behaves like the document builder factories of Android and standalone Xerces.
     */
    public static class UnawareDocumentBuilderFactory extends DocumentBuilderFactory {

        private final DocumentBuilderFactory delegate = DocumentBuilderFactory.newDefaultInstance();

        @Override
        public void setAttribute(String name, Object value) {
            if (isAccessRestriction(name)) {
                throw new IllegalArgumentException("Not supported: " + name);
            }
            delegate.setAttribute(name, value);
        }

        @Override
        public Object getAttribute(String name) {
            return delegate.getAttribute(name);
        }

        @Override
        public DocumentBuilder newDocumentBuilder() throws ParserConfigurationException {
            return delegate.newDocumentBuilder();
        }

        @Override
        public void setFeature(String name, boolean value) throws ParserConfigurationException {
            delegate.setFeature(name, value);
        }

        @Override
        public boolean getFeature(String name) throws ParserConfigurationException {
            return delegate.getFeature(name);
        }

        @Override
        public void setNamespaceAware(boolean awareness) {
            delegate.setNamespaceAware(awareness);
        }

        @Override
        public void setSchema(Schema schema) {
            delegate.setSchema(schema);
        }
    }

    /**
     * Behaves like the schema factory of standalone Xerces.
     */
    public static class UnawareSchemaFactory extends SchemaFactory {

        private final SchemaFactory delegate = SchemaFactory.newDefaultInstance();

        @Override
        public void setProperty(String name, Object object) throws SAXNotRecognizedException {
            throw new SAXNotRecognizedException(name);
        }

        @Override
        public boolean isSchemaLanguageSupported(String schemaLanguage) {
            return delegate.isSchemaLanguageSupported(schemaLanguage);
        }

        @Override
        public void setErrorHandler(ErrorHandler errorHandler) {
            delegate.setErrorHandler(errorHandler);
        }

        @Override
        public ErrorHandler getErrorHandler() {
            return delegate.getErrorHandler();
        }

        @Override
        public void setResourceResolver(LSResourceResolver resourceResolver) {
            delegate.setResourceResolver(resourceResolver);
        }

        @Override
        public LSResourceResolver getResourceResolver() {
            return delegate.getResourceResolver();
        }

        @Override
        public Schema newSchema(Source[] schemas) throws SAXException {
            return delegate.newSchema(schemas);
        }

        @Override
        public Schema newSchema() throws SAXException {
            return delegate.newSchema();
        }
    }

    /**
     * Also creates validators that behave like the ones of standalone Xerces.
     */
    public static class UnawareValidatorSchemaFactory extends UnawareSchemaFactory {

        @Override
        public Schema newSchema(Source[] schemas) throws SAXException {
            Schema schema = super.newSchema(schemas);
            return new Schema() {
                @Override
                public Validator newValidator() {
                    return new UnawareValidator(schema.newValidator());
                }

                @Override
                public ValidatorHandler newValidatorHandler() {
                    return schema.newValidatorHandler();
                }
            };
        }
    }

    private static class UnawareValidator extends Validator {

        private final Validator delegate;

        UnawareValidator(Validator delegate) {
            this.delegate = delegate;
        }

        @Override
        public void setProperty(String name, Object object) throws SAXNotRecognizedException {
            throw new SAXNotRecognizedException(name);
        }

        @Override
        public void reset() {
            delegate.reset();
        }

        @Override
        public void validate(Source source, Result result) throws SAXException, IOException {
            delegate.validate(source, result);
        }

        @Override
        public void setErrorHandler(ErrorHandler errorHandler) {
            delegate.setErrorHandler(errorHandler);
        }

        @Override
        public ErrorHandler getErrorHandler() {
            return delegate.getErrorHandler();
        }

        @Override
        public void setResourceResolver(LSResourceResolver resourceResolver) {
            delegate.setResourceResolver(resourceResolver);
        }

        @Override
        public LSResourceResolver getResourceResolver() {
            return delegate.getResourceResolver();
        }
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
