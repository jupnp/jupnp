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
package org.jupnp.support.contentdirectory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.jupnp.support.model.DIDLContent;
import org.jupnp.xml.ParserException;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * Tests for {@link DIDLParser}.
 */
class DIDLParserLoggingTest {

    @Test
    void boundsResourceWarningsAndContinuesParsing() throws Exception {
        final Logger logger = (Logger) LoggerFactory.getLogger(DIDLParser.class);
        final ListAppender<ILoggingEvent> appender = new ListAppender<>();
        final Level level = logger.getLevel();
        logger.setLevel(Level.WARN);
        appender.start();
        logger.addAppender(appender);
        try {
            DIDLParser parser = new DIDLParser();
            final DIDLContent content = parser.parse("<DIDL-Lite xmlns=\"" + DIDLContent.NAMESPACE_URI
                    + "\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\""
                    + " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                    + "<item id=\"1\" parentID=\"0\" restricted=\"0\"><dc:title>title</dc:title>"
                    + "<upnp:class>object.item</upnp:class>"
                    + "<res protocolInfo=\"invalid label\">http://host/1</res>".repeat(5)
                    + "<res protocolInfo=\"http-get:*:audio/mpeg:*\">http://host/2</res></item></DIDL-Lite>");

            assertEquals(1, content.getItems().get(0).getResources().size());
            assertEquals(4, appender.list.size());
            for (ILoggingEvent event : appender.list.subList(0, 3)) {
                assertEquals("In DIDL content, invalid resource protocol info", event.getFormattedMessage());
                assertNull(event.getThrowableProxy());
            }
            assertEquals("In DIDL content, ignored 5 resources with invalid protocol info",
                    appender.list.get(3).getFormattedMessage());

            appender.list.clear();
            parser.parse("<DIDL-Lite xmlns=\"" + DIDLContent.NAMESPACE_URI + "\"/>");
            assertEquals(0, appender.list.size());
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(level);
        }
    }

    @Test
    void boundsWarningsForObjectsWithoutTitleOrClass() throws Exception {
        final Logger logger = (Logger) LoggerFactory.getLogger(DIDLParser.class);
        final ListAppender<ILoggingEvent> appender = new ListAppender<>();
        final Level level = logger.getLevel();
        logger.setLevel(Level.WARN);
        appender.start();
        logger.addAppender(appender);
        try {
            final DIDLParser parser = new DIDLParser();
            final String didl = "<DIDL-Lite xmlns=\"" + DIDLContent.NAMESPACE_URI
                    + "\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">";
            // Character references are not normalized to spaces in attribute values
            final String id = "1&#13;&#10;2&#x85;3&#x2028;4&#x2029;5&#9;6" + "A".repeat(10000);
            final String loggedId = "1  2 3 4 5 6" + "A".repeat(244) + "...";

            final DIDLContent content = parser.parse(didl
                    + ("<item id=\"" + id + "\" parentID=\"0\" restricted=\"0\">"
                            + "<upnp:class>object.item</upnp:class></item>").repeat(5)
                    + ("<container id=\"" + id + "\" parentID=\"0\" restricted=\"0\">"
                            + "<upnp:class>object.container</upnp:class></container>").repeat(5)
                    + "</DIDL-Lite>");

            assertEquals(5, content.getItems().size());
            assertEquals(5, content.getContainers().size());
            assertEquals(4, appender.list.size());
            for (ILoggingEvent event : appender.list.subList(0, 3)) {
                assertEquals("In DIDL content, missing 'dc:title' element for item: " + loggedId,
                        event.getFormattedMessage());
            }
            assertEquals("In DIDL content, 10 'dc:title' or 'upnp:class' elements are missing in total",
                    appender.list.get(3).getFormattedMessage());

            // The count starts again with each content. Parsing fails without 'upnp:class', after all objects are read
            appender.list.clear();
            assertThrows(ParserException.class, () -> parser.parse(didl
                    + ("<container id=\"" + id + "\" parentID=\"0\" restricted=\"0\"/>").repeat(5) + "</DIDL-Lite>"));
            assertEquals(4, appender.list.size());
            assertEquals("In DIDL content, missing 'dc:title' element for container: " + loggedId,
                    appender.list.get(0).getFormattedMessage());
            assertEquals("In DIDL content, missing 'upnp:class' element for container: " + loggedId,
                    appender.list.get(1).getFormattedMessage());
            assertEquals("In DIDL content, missing 'dc:title' element for container: " + loggedId,
                    appender.list.get(2).getFormattedMessage());
            assertEquals("In DIDL content, 10 'dc:title' or 'upnp:class' elements are missing in total",
                    appender.list.get(3).getFormattedMessage());
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(level);
        }
    }

    @Test
    void boundsMessagesForInvalidWriteStatus() throws Exception {
        final Logger logger = (Logger) LoggerFactory.getLogger(DIDLParser.class);
        final ListAppender<ILoggingEvent> appender = new ListAppender<>();
        final Level level = logger.getLevel();
        logger.setLevel(Level.INFO);
        appender.start();
        logger.addAppender(appender);
        try {
            final DIDLContent content = new DIDLParser().parse("<DIDL-Lite xmlns=\"" + DIDLContent.NAMESPACE_URI
                    + "\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\""
                    + " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                    + "<item id=\"1\" parentID=\"0\" restricted=\"0\"><dc:title>title</dc:title>"
                    + "<upnp:class>object.item</upnp:class>"
                    + ("<upnp:writeStatus>1\n2" + "A".repeat(10000) + "</upnp:writeStatus>").repeat(5)
                    + "</item></DIDL-Lite>");

            assertEquals(1, content.getItems().size());
            assertEquals(4, appender.list.size());
            for (ILoggingEvent event : appender.list.subList(0, 3)) {
                assertEquals("Ignoring invalid writeStatus value: 1 2" + "A".repeat(253) + "...",
                        event.getFormattedMessage());
            }
            assertEquals("Ignored 5 invalid writeStatus values in total", appender.list.get(3).getFormattedMessage());
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(level);
        }
    }
}
