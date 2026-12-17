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
package org.jupnp.model;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

class UserConstantsTest {

    /**
     * The version is sent to other devices and has to be updated manually for each major version.
     */
    @Test
    @EnabledIfSystemProperty(named = "jupnp.version", matches = ".+", disabledReason = "Only set by the Maven build")
    void productVersionHasMajorVersionOfProject() {
        assertEquals(majorVersion(System.getProperty("jupnp.version")),
                majorVersion(UserConstants.PRODUCT_TOKEN_VERSION));
    }

    private static String majorVersion(String version) {
        return version.substring(0, version.indexOf('.'));
    }
}
