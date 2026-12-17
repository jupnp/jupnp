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
package org.jupnp.support.lastchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.support.renderingcontrol.lastchange.RenderingControlLastChangeParser;
import org.jupnp.support.renderingcontrol.lastchange.RenderingControlVariable;
import org.jupnp.util.SpecificationViolationReporter;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * Tests for {@link LastChangeParser}.
 */
class LastChangeParserTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(LastChangeParser.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level level;

    @BeforeEach
    void attachAppender() {
        level = logger.getLevel();
        logger.setLevel(Level.WARN);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
        logger.setLevel(level);
    }

    private static String event(String values) {
        return "<Event xmlns=\"urn:schemas-upnp-org:metadata-1-0/RCS/\"><InstanceID val=\"0\">" + values
                + "</InstanceID></Event>";
    }

    @Test
    void ignoresValueThatCannotBeRead() throws Exception {
        // Valid for the schema (xsd:integer), but not an i2
        LastChange lastChange = new LastChange(new RenderingControlLastChangeParser(),
                event("<VerticalKeystone val=\"99999\"/><HorizontalKeystone val=\"-5\"/>"));

        assertNull(lastChange.getEventedValue(0, RenderingControlVariable.VerticalKeystone.class));
        assertEquals((short) -5,
                lastChange.getEventedValue(0, RenderingControlVariable.HorizontalKeystone.class).getValue());
        assertEquals(1, appender.list.size());
        assertTrue(appender.list.get(0).getFormattedMessage().contains("VerticalKeystone"));
        assertTrue(appender.list.get(0).getFormattedMessage().contains("99999"));
        assertNull(appender.list.get(0).getThrowableProxy());
    }

    @Test
    void ignoredValuesAreNotLoggedOneByOne() throws Exception {
        LastChangeParser parser = new RenderingControlLastChangeParser();
        String xml = event("<VerticalKeystone val=\"99999\"/>".repeat(1000) + "<HorizontalKeystone val=\"-5\"/>");

        // The count starts again with each event
        for (int i = 0; i < 2; i++) {
            appender.list.clear();
            LastChange lastChange = new LastChange(parser, xml);

            assertEquals((short) -5,
                    lastChange.getEventedValue(0, RenderingControlVariable.HorizontalKeystone.class).getValue());
            assertEquals(4, appender.list.size());
            assertTrue(appender.list.get(3).getFormattedMessage().contains("1000"));
            for (ILoggingEvent event : appender.list) {
                assertNull(event.getThrowableProxy());
            }
        }
    }

    @Test
    void abbreviatesLoggedReason() throws Exception {
        new LastChange(new RenderingControlLastChangeParser(),
                event("<VerticalKeystone val=\"" + "9".repeat(100000) + "\"/>"));

        assertEquals(1, appender.list.size());
        assertTrue(appender.list.get(0).getFormattedMessage().length() < 500);
    }

    @Test
    void loggedFieldsCannotStartNewLine() throws Exception {
        // Valid for the schema (xsd:string), and character references are not normalized to spaces
        new LastChange(new RenderingControlLastChangeParser(),
                event("<Volume channel=\"A&#13;&#10;B&#x85;C&#x2028;D&#x2029;E&#9;F\" val=\"1\"/>"));

        assertEquals(1, appender.list.size());
        String message = appender.list.get(0).getFormattedMessage();
        assertTrue(message.startsWith("Error reading event XML, ignoring value 'Volume': "), message);
        assertTrue(message.endsWith("A  B C D E F"), message);
    }

    @Test
    void reportsNumberOfIgnoredValuesWhenParsingFails() {
        // Not well-formed after the values that are ignored
        String xml = event("<VerticalKeystone val=\"99999\"/>".repeat(10) + "<Unclosed>");

        assertThrows(Exception.class, () -> new LastChange(new RenderingControlLastChangeParser(), xml));

        assertEquals(4, appender.list.size());
        assertEquals("Error reading event XML, ignored 10 values in total", appender.list.get(3).getFormattedMessage());
    }

    @Test
    void negativeUnsignedValuesAreReportedInLimitedLength() throws Exception {
        Logger reporterLogger = (Logger) LoggerFactory.getLogger(SpecificationViolationReporter.class);
        ListAppender<ILoggingEvent> reporterAppender = new ListAppender<>();
        reporterAppender.start();
        reporterLogger.addAppender(reporterAppender);
        SpecificationViolationReporter.enableReporting();
        try {
            // Valid for the schema (xsd:unsignedInt). Such a value is not ignored but read as 0, and reported as a
            // violation of the specification
            LastChange lastChange = new LastChange(new RenderingControlLastChangeParser(),
                    event("<Volume channel=\"Master\" val=\"-" + "0".repeat(10000) + "\"/>"));

            assertEquals(0,
                    lastChange.getEventedValue(0, RenderingControlVariable.Volume.class).getValue().getVolume());
            assertEquals(0, appender.list.size());
            assertEquals(1, reporterAppender.list.size());
            assertEquals("UPnP specification violation: Invalid negative integer value '-" + "0".repeat(31)
                    + "...', assuming value 0!", reporterAppender.list.get(0).getFormattedMessage());
        } finally {
            reporterLogger.detachAppender(reporterAppender);
        }
    }
}
