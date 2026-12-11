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
package org.jupnp.transport.javax.servlet.async;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;

import javax.servlet.ServletOutputStream;

import org.junit.jupiter.api.Test;

class AsyncUtilTest {

    @Test
    void detectsAsyncDispatchAndNonBlockingWritesSeparately() {
        assertTrue(AsyncUtil.SERVLET3_SUPPORT);
        assertTrue(AsyncUtil.hasMethod(ServletOutputStream.class, "isReady"));
        assertTrue(AsyncUtil.NON_BLOCKING_WRITE_SUPPORT);
        assertFalse(AsyncUtil.hasMethod(OutputStream.class, "isReady"));
    }
}
