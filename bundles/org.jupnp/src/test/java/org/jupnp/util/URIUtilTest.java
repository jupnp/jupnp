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
package org.jupnp.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;

import org.junit.jupiter.api.Test;

/**
 * The URIs that are converted to URLs are text of remote devices, which must not select the URL handler (and, for an
 * unknown scheme, the lookup of one with the <code>URLStreamHandlerFactory</code> of the JVM).
 */
class URIUtilTest {

    private static final String[] OTHER_SCHEMES = { "file:///foo.xml", "jar:file:/foo.jar!/foo.xml",
            "ftp://10.0.0.1/foo.xml", "x1:x", "x2://10.0.0.1/foo.xml" };

    @Test
    void createAbsoluteURL() throws Exception {
        URL baseURL = new URL("http://10.0.0.1:8080/dev/desc.xml");
        URI baseURI = baseURL.toURI();

        assertEquals("http://10.0.0.1:8080/dev/svc.xml", URIUtil.createAbsoluteURL(baseURL, "svc.xml").toString());
        assertEquals("http://10.0.0.1:8080/svc.xml",
                URIUtil.createAbsoluteURL(baseURI, URI.create("/svc.xml")).toString());
        assertEquals("http://10.0.0.2/svc.xml",
                URIUtil.createAbsoluteURL(baseURL, "http://10.0.0.2/svc.xml").toString());
        assertEquals("https://10.0.0.2/svc.xml",
                URIUtil.createAbsoluteURL((URL) null, "HTTPS://10.0.0.2/svc.xml").toString());
    }

    @Test
    void createAbsoluteURLWithOtherScheme() throws Exception {
        URL baseURL = new URL("http://10.0.0.1:8080/dev/desc.xml");
        URI baseURI = baseURL.toURI();

        for (String s : OTHER_SCHEMES) {
            assertThrows(IllegalArgumentException.class, () -> URIUtil.createAbsoluteURL(baseURL, s), s);
            assertThrows(IllegalArgumentException.class, () -> URIUtil.createAbsoluteURL((URL) null, s), s);
            assertThrows(IllegalArgumentException.class, () -> URIUtil.createAbsoluteURL(baseURI, URI.create(s)), s);
        }
    }

    @Test
    void toHttpURL() throws Exception {
        assertEquals("http://10.0.0.1:8080/desc.xml", URIUtil.toHttpURL("http://10.0.0.1:8080/desc.xml").toString());
        assertEquals("http://10.0.0.1:8080/desc.xml",
                URIUtil.toHttpURL("\n  HTTP://10.0.0.1:8080/desc.xml\n").toString());
        assertEquals("https://10.0.0.1/", URIUtil.toHttpURL(URI.create("https://10.0.0.1/")).toString());

        for (String s : OTHER_SCHEMES) {
            assertThrows(MalformedURLException.class, () -> URIUtil.toHttpURL(s), s);
            assertThrows(MalformedURLException.class, () -> URIUtil.toHttpURL(URI.create(s)), s);
        }
        assertThrows(MalformedURLException.class, () -> URIUtil.toHttpURL("10.0.0.1/desc.xml"));
        assertThrows(MalformedURLException.class, () -> URIUtil.toHttpURL(""));
        assertThrows(IllegalArgumentException.class, () -> URIUtil.toHttpURL(URI.create("desc.xml")));
    }

    @Test
    void percentEncodeAndDecode() {
        assertEquals("a+b%26c%3D%C3%A9%E2%82%AC", URIUtil.percentEncode("a b&c=\u00e9\u20ac"));
        assertEquals("a b&c=\u00e9\u20ac", URIUtil.percentDecode("a+b%26c%3D%C3%A9%E2%82%AC"));
        assertEquals("", URIUtil.percentEncode(null));
        assertEquals("", URIUtil.percentDecode(null));
        assertThrows(IllegalArgumentException.class, () -> URIUtil.percentDecode("%zz"));
    }
}
