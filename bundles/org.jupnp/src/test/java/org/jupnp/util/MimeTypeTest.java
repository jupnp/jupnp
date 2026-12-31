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
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * Tests for {@link MimeType}.
 */
class MimeTypeTest {

    @Test
    void parseParameters() {
        MimeType mimeType = MimeType.valueOf("text/xml; charset=\"utf-8\";a=b;flag;c=\"x;y=z\";d=\"q\\\"r\"; e = f ");
        assertEquals("text", mimeType.getType());
        assertEquals("xml", mimeType.getSubtype());
        assertEquals(Map.of("charset", "utf-8", "a", "b", "flag", "", "c", "x;y=z", "d", "q\"r", "e", "f"),
                mimeType.getParameters());
    }

    @Test
    void parseParameterWithoutValueBeforeParameterWithValue() {
        assertEquals(Map.of("flag", "", "a", "b"), MimeType.valueOf("text/xml;flag;a=b").getParameters());
    }

    @Test
    void parseManyParametersWithValueInLinearTime() {
        // The cost of a parameter must not depend on the length of what follows it
        String value = "image/png;" + "a=b;".repeat(1_000_000);
        MimeType mimeType = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> MimeType.valueOf(value));
        assertEquals(Map.of("a", "b"), mimeType.getParameters());
    }

    @Test
    void parseManyParametersWithoutValueInLinearTime() {
        String value = "image/png;" + "flag;".repeat(1_000_000);
        MimeType mimeType = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> MimeType.valueOf(value));
        assertEquals(Map.of("flag", ""), mimeType.getParameters());
    }

    @Test
    void hashCodeIsCaseInsensitiveAcrossLocales() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("tr", "TR"));
            MimeType upper = MimeType.valueOf("IMAGE/ICON");
            MimeType lower = MimeType.valueOf("image/icon");
            assertEquals(lower, upper);
            assertEquals(lower.hashCode(), upper.hashCode());
        } finally {
            Locale.setDefault(previous);
        }
    }
}
