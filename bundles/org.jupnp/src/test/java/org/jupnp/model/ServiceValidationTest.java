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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.model.meta.Action;
import org.jupnp.model.meta.ActionArgument;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.meta.Service;
import org.jupnp.model.meta.StateVariable;
import org.jupnp.model.meta.StateVariableTypeDetails;
import org.jupnp.model.types.Datatype;
import org.jupnp.model.types.UDAServiceId;
import org.jupnp.model.types.UDAServiceType;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * Tests for {@link Service#validate()}.
 */
class ServiceValidationTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(Service.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @BeforeEach
    void attachAppender() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void discardsInvalidActionsWithOneWarning() throws Exception {
        RemoteService service = new RemoteService(new UDAServiceType("SwitchPower"), new UDAServiceId("SwitchPower"),
                URI.create("scpd.xml"), URI.create("control"), URI.create("event"),
                new Action[] { action("GetTarget", "Target"), action("GetStatus", "NoSuchVariable"),
                        action("SetTarget", "NoSuchVariable") },
                new StateVariable[] { new StateVariable("Target",
                        new StateVariableTypeDetails(Datatype.Builtin.BOOLEAN.getDatatype())) });

        assertTrue(service.validate().isEmpty());

        assertEquals(1, service.getActions().length);
        assertEquals("GetTarget", service.getActions()[0].getName());
        List<ILoggingEvent> warnings = appender.list.stream().filter(event -> event.getLevel() == Level.WARN)
                .collect(Collectors.toList());
        assertEquals(1, warnings.size());
        String message = warnings.get(0).getFormattedMessage();
        assertTrue(
                message.startsWith(
                        "Discarded 2 invalid actions of service 'urn:upnp-org:serviceId:SwitchPower', examples: "),
                message);
        assertTrue(message.contains("GetStatus") && message.contains("SetTarget"), message);
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void limitsTheNumberAndLengthOfDiagnosticSamples() throws Exception {
        Action[] actions = IntStream.range(0, 10)
                .mapToObj(index -> action("Invalid" + index + "\n" + "LongName".repeat(15), "NoSuchVariable"))
                .toArray(Action[]::new);
        RemoteService service = new RemoteService(new UDAServiceType("SwitchPower"), new UDAServiceId("SwitchPower"),
                URI.create("scpd.xml"), URI.create("control"), URI.create("event"), actions, new StateVariable[0]);

        assertTrue(service.validate().isEmpty());
        assertEquals(0, service.getActions().length);
        List<String> warnings = appender.list.stream().filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage).collect(Collectors.toList());
        assertEquals(1, warnings.size());
        String warning = warnings.get(0);
        assertTrue(warning.startsWith("Discarded 10 invalid actions"), warning);
        assertEquals(3, Pattern.compile("Invalid[0-9]\\?").matcher(warning).results().count());
        assertFalse(warning.contains("LongName".repeat(15)), warning);
        assertFalse(warning.contains("\n"), warning);
        assertTrue(warning.length() < 350, warning);
    }

    private static Action action(String name, String relatedStateVariable) {
        return new Action(name, new ActionArgument[] {
                new ActionArgument("Value", relatedStateVariable, ActionArgument.Direction.OUT) });
    }
}
