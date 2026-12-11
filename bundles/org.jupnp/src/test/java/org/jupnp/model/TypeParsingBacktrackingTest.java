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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jupnp.model.types.DeviceType;
import org.jupnp.model.types.InvalidValueException;
import org.jupnp.model.types.ServiceType;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDAServiceType;

/**
 * The type patterns ignore whatever follows the version number. This must include the line terminators that are not
 * removed as white space (NEL, LS, PS), otherwise a long version number followed by one of them makes the patterns
 * backtrack in quadratic time.
 */
class TypeParsingBacktrackingTest {

    private static final String[] LINE_TERMINATORS = { "\u0085", "\u2028", "\u2029" };

    private static final String DIGITS = "1".repeat(100_000);

    @ParameterizedTest
    @ValueSource(strings = { "urn:schemas-upnp-org:service:x:", "urn:example-com:service:x:",
            "urn:example-com:serviceId:x:", "urn:example-com:service:x:y:", "urn:example-com:serviceId:x:y:" })
    void longServiceTypeVersionIsRejectedQuickly(String prefix) {
        for (String terminator : LINE_TERMINATORS) {
            String s = prefix + DIGITS + terminator;
            assertTimeoutPreemptively(Duration.ofSeconds(5),
                    () -> assertThrows(InvalidValueException.class, () -> ServiceType.valueOf(s)));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "urn:schemas-upnp-org:device:x:", "urn:example-com:device:x:", "urn:example-com:device::",
            "urn:example-com:device:x:y:" })
    void longDeviceTypeVersionIsRejectedQuickly(String prefix) {
        for (String terminator : LINE_TERMINATORS) {
            String s = prefix + DIGITS + terminator;
            assertTimeoutPreemptively(Duration.ofSeconds(5),
                    () -> assertThrows(InvalidValueException.class, () -> DeviceType.valueOf(s)));
        }
    }

    @Test
    void longUDATypeVersionIsRejectedQuickly() {
        for (String terminator : LINE_TERMINATORS) {
            String service = "urn:schemas-upnp-org:service:x:" + DIGITS + terminator;
            assertTimeoutPreemptively(Duration.ofSeconds(5),
                    () -> assertThrows(InvalidValueException.class, () -> UDAServiceType.valueOf(service)));
            String device = "urn:schemas-upnp-org:device:x:" + DIGITS + terminator;
            assertTimeoutPreemptively(Duration.ofSeconds(5),
                    () -> assertThrows(InvalidValueException.class, () -> UDADeviceType.valueOf(device)));
        }
    }

    @Test
    void lineTerminatorAfterVersionIsIgnored() {
        for (String terminator : LINE_TERMINATORS) {
            assertEquals("urn:schemas-upnp-org:service:Foo:2",
                    ServiceType.valueOf("urn:schemas-upnp-org:service:Foo:2" + terminator).toString());
            assertEquals("urn:example-com:service:Foo:2",
                    ServiceType.valueOf("urn:example-com:service:Foo:2" + terminator).toString());
            assertEquals("urn:schemas-upnp-org:device:Foo:2",
                    DeviceType.valueOf("urn:schemas-upnp-org:device:Foo:2" + terminator).toString());
            assertEquals("urn:example-com:device:Foo:2",
                    DeviceType.valueOf("urn:example-com:device:Foo:2" + terminator).toString());
        }
    }
}
