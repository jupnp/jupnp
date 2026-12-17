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

import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.model.types.Datatype;
import org.jupnp.util.SpecificationViolationReporter;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * Tests the reporting of characters in a {@link VariableValue} which are invalid in XML: the sender of a value chooses
 * how many of its characters are invalid, so the number of reports must not grow with it.
 */
class VariableValueInvalidXMLTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(SpecificationViolationReporter.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @BeforeEach
    void attachAppender() {
        appender.start();
        logger.addAppender(appender);
        SpecificationViolationReporter.enableReporting();
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
    }

    @Test
    void reportsNothingForValidChars() {
        assertEquals(List.of(), reportsFor("a\t\r\né🎵"));
    }

    @Test
    void reportsSingleInvalidChar() {
        assertEquals(List.of("UPnP specification violation: Found 1 invalid XML char(s), first invalid char code: 0"),
                reportsFor("abc\u0000def"));
    }

    @Test
    void reportsInvalidCharsOncePerValue() {
        List<String> reports = reportsFor("abc" + "\u0001".repeat(999) + "\u0002");

        assertEquals(1, reports.size());
        assertEquals("UPnP specification violation: Found 1000 invalid XML char(s), first invalid char code: 1",
                reports.get(0));
    }

    private List<String> reportsFor(String value) {
        new VariableValue(Datatype.Builtin.STRING.getDatatype(), value);
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).collect(Collectors.toList());
    }
}
