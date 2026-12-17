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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class QueryTest {

    @Test
    void decodesNamesAndValues() {
        Query query = new Query("a+b=%C3%A9%E2%82%AC&a+b=2&empty=&x%3Dy=1%262");

        assertArrayEquals(new String[] { "\u00e9\u20ac", "2" }, query.getValues("a b"));
        assertEquals("", query.get("empty"));
        assertEquals("1&2", query.get("x=y"));
    }

    @Test
    void rejectsInvalidEncoding() {
        assertThrows(IllegalArgumentException.class, () -> new Query("a=%zz"));
    }
}
