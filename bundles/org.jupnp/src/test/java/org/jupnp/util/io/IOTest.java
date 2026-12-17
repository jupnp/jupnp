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
package org.jupnp.util.io;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import org.junit.jupiter.api.Test;

class IOTest {

    @Test
    void readAllBytesWithoutLimit() throws IOException {
        byte[] data = new byte[3000];
        data[0] = 1;
        data[2999] = 2;
        assertArrayEquals(data, IO.readAllBytes(new ByteArrayInputStream(data)));
        assertArrayEquals(new byte[0], IO.readAllBytes(new ByteArrayInputStream(new byte[0])));
    }

    @Test
    void readAllBytesUpToLimit() throws IOException {
        byte[] data = new byte[3000];
        assertArrayEquals(data, IO.readAllBytes(new ByteArrayInputStream(data), 3000));
        assertArrayEquals(data, IO.readAllBytes(new ByteArrayInputStream(data), 4000));
        assertArrayEquals(new byte[0], IO.readAllBytes(new ByteArrayInputStream(new byte[0]), 0));
    }

    @Test
    void readAllBytesExceedingLimit() {
        byte[] data = new byte[3000];
        assertThrows(IOException.class, () -> IO.readAllBytes(new ByteArrayInputStream(data), 2999));
        assertThrows(IOException.class, () -> IO.readAllBytes(new ByteArrayInputStream(data), 0));
    }
}
