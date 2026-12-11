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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.model.meta.Action;
import org.jupnp.model.meta.ActionArgument;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.meta.StateVariable;
import org.jupnp.model.meta.StateVariableTypeDetails;
import org.jupnp.model.types.Datatype;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDAServiceId;
import org.jupnp.model.types.UDAServiceType;
import org.jupnp.util.SpecificationViolationReporter;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * Tests for the specification violations reported by {@link Action#validate()}.
 */
class ActionValidationTest {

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
    void reportsNothingForSingleReturnValueAsFirstOutArgument() throws Exception {
        createRemoteDevice(new ActionArgument<>("In", "Foo", ActionArgument.Direction.IN),
                new ActionArgument<>("Out0", "Foo", ActionArgument.Direction.OUT, true),
                new ActionArgument<>("Out1", "Foo", ActionArgument.Direction.OUT));

        assertEquals(List.of(), reports());
    }

    @Test
    void reportsReturnValueBehindOtherOutArgumentsOncePerAction() throws Exception {
        RemoteDevice device = createRemoteDevice(new ActionArgument<>("Out0", "Foo", ActionArgument.Direction.OUT),
                new ActionArgument<>("Out1", "Foo", ActionArgument.Direction.OUT),
                new ActionArgument<>("Out2", "Foo", ActionArgument.Direction.OUT),
                new ActionArgument<>("Out3", "Foo", ActionArgument.Direction.OUT, true));

        assertEquals(
                List.of("UPnP specification violation of device '" + device
                        + "': Argument 'Out3' of action 'GetFoo' is <retval/> but not the first OUT argument"),
                reports());
    }

    @Test
    void reportsMultipleReturnValuesOncePerAction() throws Exception {
        ActionArgument<RemoteService>[] arguments = new ActionArgument[50];
        for (int i = 0; i < arguments.length; i++) {
            arguments[i] = new ActionArgument<>("Out" + i, "Foo", ActionArgument.Direction.OUT, true);
        }
        RemoteDevice device = createRemoteDevice(arguments);

        assertEquals(
                List.of("UPnP specification violation of device '" + device
                        + "': Only one argument of action 'GetFoo' can be <retval/>",
                        "UPnP specification violation of device '" + device
                                + "': Argument 'Out49' of action 'GetFoo' is <retval/> but not the first OUT argument"),
                reports());
        assertEquals(1, device.getServices()[0].getActions().length);
    }

    @Test
    void reportsInputReturnValuesOncePerAction() throws Exception {
        RemoteDevice device = createRemoteDevice(
                new ActionArgument<>("First", "Foo", ActionArgument.Direction.IN, true),
                new ActionArgument<>("Second", "Foo", ActionArgument.Direction.IN, true));

        assertEquals(List
                .of("UPnP specification violation of device '" + device + "': Input argument can not have <retval/>"),
                reports());
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void limitsReportsForInvalidNamesPerService() throws Exception {
        // 10 state variables, 10 actions and 10 arguments, all with an invalid name that is long and has a line break
        String filler = "\n" + "LongName".repeat(50);
        StateVariable[] stateVariables = new StateVariable[10];
        Action[] actions = new Action[stateVariables.length];
        for (int i = 0; i < stateVariables.length; i++) {
            stateVariables[i] = new StateVariable<>("bad variable " + i + filler,
                    new StateVariableTypeDetails(Datatype.Builtin.STRING.getDatatype()));
            actions[i] = new Action<>("bad action " + i + filler,
                    new ActionArgument[] { new ActionArgument<>("bad argument " + i + filler,
                            stateVariables[i].getName(), ActionArgument.Direction.IN) });
        }
        RemoteService service = new RemoteService(new UDAServiceType("Foo", 1), new UDAServiceId("Foo"),
                URI.create("/scpd.xml"), URI.create("/control"), URI.create("/events"), actions, stateVariables);
        RemoteDevice device = new RemoteDevice(SampleData.createRemoteDeviceIdentity(), new UDADeviceType("Foo", 1),
                new DeviceDetails("Foo"), service);

        String prefix = "UPnP specification violation of device '" + device + "': ";
        List<String> reports = reports();
        assertEquals(4, reports.size(), reports.toString());
        // The state variables are validated first, in no particular order
        String report = prefix + "Invalid state variable name: ";
        for (int i = 0; i < 3; i++) {
            assertTrue(reports.get(i).startsWith(report + "(StateVariable, Name: bad variable "), reports.get(i));
            assertTrue(reports.get(i).substring(report.length()).matches("[^\\p{Cntrl}]{80}…"), reports.get(i));
        }
        assertEquals(prefix + "27 more violations in the descriptor of service '" + service.getServiceId()
                + "' are not reported", reports.get(3));
        assertEquals(10, device.getServices()[0].getActions().length);
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void limitsReportsForReturnValuesPerService() throws Exception {
        Action[] actions = new Action[10];
        for (int i = 0; i < actions.length; i++) {
            actions[i] = new Action<>("GetFoo" + i,
                    new ActionArgument[] { new ActionArgument<>("Out0", "Foo", ActionArgument.Direction.OUT),
                            new ActionArgument<>("Out1\r\n" + "LongName".repeat(50), "Foo",
                                    ActionArgument.Direction.OUT, true) });
        }
        RemoteService service = new RemoteService(new UDAServiceType("Foo", 1), new UDAServiceId("Foo"),
                URI.create("/scpd.xml"), URI.create("/control"), URI.create("/events"), actions,
                new StateVariable[] { new StateVariable<>("Foo",
                        new StateVariableTypeDetails(Datatype.Builtin.STRING.getDatatype())) });
        RemoteDevice device = new RemoteDevice(SampleData.createRemoteDeviceIdentity(), new UDADeviceType("Foo", 1),
                new DeviceDetails("Foo"), service);

        // Every action has a misplaced <retval/> and an invalid argument name
        String prefix = "UPnP specification violation of device '" + device + "': ";
        List<String> reports = reports();
        assertEquals(4, reports.size(), reports.toString());
        // The actions are validated in no particular order
        String argument = "Out1??" + "LongName".repeat(50).substring(0, 74) + "…";
        String misplacedReturnValue = Pattern.quote(prefix + "Argument '" + argument + "' of action 'GetFoo") + "[0-9]"
                + Pattern.quote("' is <retval/> but not the first OUT argument");
        assertTrue(reports.get(0).matches(misplacedReturnValue), reports.get(0));
        assertEquals(prefix + "Invalid argument name: (ActionArgument, OUT) "
                + argument.substring(0, 80 - "(ActionArgument, OUT) ".length()) + "…", reports.get(1));
        assertTrue(reports.get(2).matches(misplacedReturnValue), reports.get(2));
        assertEquals(prefix + "17 more violations in the descriptor of service '" + service.getServiceId()
                + "' are not reported", reports.get(3));
        for (String report : reports) {
            assertEquals(-1, report.indexOf('\n'), report);
            assertEquals(-1, report.indexOf('\r'), report);
        }
    }

    @Test
    void doesNotLimitReportsOfItemsValidatedOnTheirOwn() throws Exception {
        RemoteDevice device = createRemoteDevice(
                new ActionArgument<>("bad argument", "Foo", ActionArgument.Direction.IN));
        assertEquals(1, reports().size(), reports().toString());

        // The validation of the service is over, its limit does not apply to later validations on this thread
        ActionArgument<RemoteService> argument = device.getServices()[0].getActions()[0].getArguments()[0];
        for (int i = 0; i < 5; i++) {
            argument.validate();
        }
        assertEquals(6, reports().size(), reports().toString());
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void reportsInvalidNameOfStateVariableWithoutDatatype() throws Exception {
        // A state variable of a remote descriptor without <dataType> has no datatype, its toString() fails
        RemoteService service = new RemoteService(new UDAServiceType("Foo", 1), new UDAServiceId("Foo"),
                URI.create("/scpd.xml"), URI.create("/control"), URI.create("/events"), new Action[0],
                new StateVariable[] { new StateVariable<>("bad variable", new StateVariableTypeDetails(null)) });

        ValidationException exception = assertThrows(ValidationException.class,
                () -> new RemoteDevice(SampleData.createRemoteDeviceIdentity(), new UDADeviceType("Foo", 1),
                        new DeviceDetails("Foo"), service));

        assertEquals(List.of("Service state variable has no datatype"),
                exception.getErrors().stream().map(ValidationError::getMessage).collect(Collectors.toList()));
        List<String> reports = reports();
        assertEquals(1, reports.size(), reports.toString());
        assertTrue(
                reports.get(0).endsWith(
                        "': Invalid state variable name: [FAILED toString() of " + StateVariable.class.getName() + "]"),
                reports.get(0));
    }

    @SafeVarargs
    private static RemoteDevice createRemoteDevice(ActionArgument<RemoteService>... arguments) throws Exception {
        RemoteService service = new RemoteService(new UDAServiceType("Foo", 1), new UDAServiceId("Foo"),
                URI.create("/scpd.xml"), URI.create("/control"), URI.create("/events"),
                new Action[] { new Action<>("GetFoo", arguments) }, new StateVariable[] { new StateVariable<>("Foo",
                        new StateVariableTypeDetails(Datatype.Builtin.STRING.getDatatype())) });
        return new RemoteDevice(SampleData.createRemoteDeviceIdentity(), new UDADeviceType("Foo", 1),
                new DeviceDetails("Foo"), service);
    }

    private List<String> reports() {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).collect(Collectors.toList());
    }
}
