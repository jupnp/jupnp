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
package org.jupnp.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class HeadersTest {

    @Test
    void parsedHeadersAreCaseInsensitive() {
        Headers headers = new Headers(stream("CACHE-CONTROL: max-age=1800\r\nlocation: foo\r\nExt: \r\n\r\n"));

        assertEquals(3, headers.size());
        for (String name : List.of("CACHE-CONTROL", "cache-control", "Cache-control", "cACHE-cONTROL")) {
            assertEquals("max-age=1800", headers.getFirstHeader(name));
            assertTrue(headers.containsKey(name));
        }
        assertEquals("foo", headers.getFirstHeader("LOCATION"));
        assertTrue(headers.containsKey("EXT"));
        assertNull(headers.getFirstHeader("EXT"));
    }

    @Test
    void repeatedAndFoldedHeadersAreParsed() {
        Headers headers = new Headers(
                stream("X-FOO: a\r\nSERVER: foo/1\r\n bar/2\r\n\tbaz/3\r\nx-foo: b\r\n c\r\n\r\n"));

        assertEquals(2, headers.size());
        assertEquals(List.of("a", "bc"), headers.get("X-Foo"));
        assertEquals(List.of("foo/1bar/2baz/3"), headers.get("Server"));
    }

    @Test
    void emptyHeaderNameIsAccepted() {
        Headers headers = new Headers(stream("HOST: foo\r\n: junk\r\n more\r\nST: bar\r\n\r\n"));

        assertEquals("foo", headers.getFirstHeader("HOST"));
        assertEquals("junkmore", headers.getFirstHeader(""));
        assertEquals("bar", headers.getFirstHeader("ST"));
    }

    @Test
    void namesAreOnlyNormalizedWhenEnabled() {
        Headers normalized = new Headers();
        normalized.set("X-FOO", "a");
        normalized.set("x-foo", "b");
        assertEquals("{X-foo=[b]}", normalized.map.toString());

        Headers original = new Headers(false);
        original.set("X-FOO", "a");
        assertEquals("{X-FOO=[a]}", original.map.toString());
        assertNull(original.getFirstHeader("X-Foo"));
    }

    /**
     * Some devices only accept the spelling of the SOAP specification.
     */
    @Test
    void soapActionHasNameOfSoapSpecification() {
        for (String name : List.of("SOAPACTION", "Soapaction", "soapaction", "SOAPAction")) {
            Headers headers = new Headers();
            headers.add(name, "a");

            assertEquals(Set.of("SOAPAction"), headers.keySet());
            assertEquals("a", headers.getFirstHeader("SOAPACTION"));
            assertEquals("a", headers.getFirstHeader("Soapaction"));
            assertTrue(headers.containsKey("soapaction"));
        }
    }

    @Test
    void splitHeaderCanBeOverridden() {
        Headers headers = new Headers(stream("HOST: foo\r\nST: bar\r\n\r\n")) {
            @Override
            protected String[] splitHeader(String sb) {
                String[] header = super.splitHeader(sb);
                return new String[] { "X-" + header[0], header[1] };
            }
        };

        assertEquals(Set.of("X-host", "X-st"), headers.keySet());
    }

    private static ByteArrayInputStream stream(String headers) {
        return new ByteArrayInputStream(headers.getBytes(StandardCharsets.US_ASCII));
    }
}
