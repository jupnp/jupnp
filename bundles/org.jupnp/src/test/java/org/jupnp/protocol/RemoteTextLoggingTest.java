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
package org.jupnp.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jupnp.binding.annotations.AnnotationLocalServiceBinder;
import org.jupnp.binding.annotations.UpnpAction;
import org.jupnp.binding.annotations.UpnpInputArgument;
import org.jupnp.binding.annotations.UpnpService;
import org.jupnp.binding.annotations.UpnpServiceId;
import org.jupnp.binding.annotations.UpnpServiceType;
import org.jupnp.binding.annotations.UpnpStateVariable;
import org.jupnp.binding.xml.DeviceDescriptorBinder;
import org.jupnp.binding.xml.RecoveringUDA10DeviceDescriptorBinderImpl;
import org.jupnp.binding.xml.UDA10DeviceDescriptorBinderImpl;
import org.jupnp.controlpoint.SubscriptionCallback;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.DefaultServiceManager;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.GENASubscription;
import org.jupnp.model.gena.RemoteGENASubscription;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.UpnpMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.message.header.SoapActionHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.DeviceIdentity;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.types.InvalidValueException;
import org.jupnp.model.types.SoapActionType;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDN;
import org.jupnp.model.types.UnsignedIntegerFourBytes;
import org.jupnp.protocol.sync.ReceivingAction;
import org.jupnp.util.SpecificationViolationReporter;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;

/**
 * Text that was sent by a remote peer must not be able to add lines to the log.
 */
class RemoteTextLoggingTest {

    private static final Pattern CONTROL_CHARACTER = Pattern.compile("[\\p{Cc}\u2028\u2029]");

    private final Logger logger = (Logger) LoggerFactory.getLogger("org.jupnp");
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

    @ParameterizedTest
    @ValueSource(strings = { //
            "<friendlyName>Lamp%s</friendlyName><UPC>1%s</UPC><UDN>uuid:lamp</UDN>", //
            "<friendlyName>Lamp</friendlyName><UDN>uuid:lamp%s</UDN>"
                    + "<iconList><icon><mimetype>image/png</mimetype><width>0</width><height>0</height>"
                    + "<depth>8</depth><url>/icon</url></icon></iconList>", //
            "<friendlyName>Lamp</friendlyName><UDN>uuid:lamp</UDN><iconList><icon><width>16%s</width></icon></iconList>", //
            "<friendlyName>Lamp</friendlyName><UDN>uuid:lamp</UDN><iconList><icon><mimetype>a%s</mimetype>"
                    + "<width>16</width><height>16</height><depth>8%s</depth><url>/icon</url></icon></iconList>", //
            "<friendlyName>Lamp</friendlyName><UDN>uuid:lamp</UDN>"
                    + "<dlna:X_DLNADOC xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">a%s</dlna:X_DLNADOC>", //
            "<friendlyName>Lamp</friendlyName><UDN>uuid:lamp</UDN><serviceList><service>"
                    + "<serviceType>urn:a:b%s</serviceType><serviceId>a:b:c:d%s</serviceId>"
                    + "</service></serviceList>" })
    void deviceDescriptor(String elements) throws Exception {
        String descriptor = "<?xml version=\"1.0\"?>\n<root xmlns=\"urn:schemas-upnp-org:device-1-0\">"
                + "<specVersion><major>1</major><minor>0</minor></specVersion><device>"
                + "<deviceType>urn:schemas-upnp-org:device:BinaryLight:1</deviceType>"
                + elements.replace("%s", "&#13;&#10;forged&#x9b;&#x2028;") + "</device></root>";

        for (DeviceDescriptorBinder binder : List.of(new UDA10DeviceDescriptorBinderImpl(),
                new RecoveringUDA10DeviceDescriptorBinderImpl())) {
            MockUpnpService upnpService = new MockUpnpService(new MockUpnpServiceConfiguration() {
                @Override
                public DeviceDescriptorBinder getDeviceDescriptorBinderUDA10() {
                    return binder;
                }
            });
            upnpService.startup();
            try {
                InetAddress loopback = InetAddress.getLoopbackAddress();
                RemoteDevice announced = new RemoteDevice(new RemoteDeviceIdentity(new UDN("lamp"), 1800,
                        URI.create("http://127.0.0.1:1/device.xml").toURL(), null, loopback));
                new RetrieveRemoteDescriptors(upnpService, announced).describe(descriptor);
            } finally {
                upnpService.shutdown();
            }
        }
        assertLoggedOnSingleLines();
    }

    @ParameterizedTest
    @ValueSource(strings = { "Enabled", "Link", "Level" })
    void actionArgument(String name) throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        try {
            LocalService<TestService> service = new AnnotationLocalServiceBinder().read(TestService.class);
            service.setManager(new DefaultServiceManager<>(service, TestService.class));
            LocalDevice device = new LocalDevice(new DeviceIdentity(new UDN("lamp")), new UDADeviceType("BinaryLight"),
                    new DeviceDetails("Lamp"), service);
            upnpService.getRegistry().addDevice(device);

            String action = "Set" + name;
            StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.POST,
                    upnpService.getConfiguration().getNamespace().getControlPath(service));
            request.getHeaders().add(UpnpHeader.Type.CONTENT_TYPE,
                    new ContentTypeHeader(ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8));
            request.getHeaders().add(UpnpHeader.Type.SOAPACTION,
                    new SoapActionHeader(new SoapActionType(service.getServiceType(), action)));
            request.setBody(UpnpMessage.BodyType.STRING,
                    "<?xml version=\"1.0\"?>\n"
                            + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:" + action
                            + " xmlns:u=\"" + service.getServiceType() + "\"><" + name + ">-1&#13;&#10;forged&#x9b;</"
                            + name + "></u:" + action + "></s:Body></s:Envelope>");
            new ReceivingAction(upnpService, request).run();
        } finally {
            upnpService.shutdown();
        }
        assertLoggedOnSingleLines();
    }

    @Test
    void eventMessage() {
        new SubscriptionCallback(null) {
            @Override
            protected void failed(GENASubscription subscription, UpnpResponse responseStatus, Exception exception,
                    String defaultMsg) {
            }

            @Override
            protected void established(GENASubscription subscription) {
            }

            @Override
            protected void ended(GENASubscription subscription, CancelReason reason, UpnpResponse responseStatus) {
            }

            @Override
            protected void eventReceived(GENASubscription subscription) {
            }

            @Override
            protected void eventsMissed(GENASubscription subscription, int numberOfMissedEvents) {
            }

            void receive(UnsupportedDataException e) {
                invalidMessage((RemoteGENASubscription) null, e);
            }
        }.receive(new UnsupportedDataException("Can't transform message payload",
                new InvalidValueException("Invalid boolean value string: 1\r\nforged"), "<Enabled>1\r\nforged"));

        assertLoggedOnSingleLines();
    }

    private void assertLoggedOnSingleLines() {
        List<ILoggingEvent> events = appender.list.stream()
                .filter(event -> event.getLevel().isGreaterOrEqual(Level.INFO)).collect(Collectors.toList());
        assertFalse(events.stream().noneMatch(event -> event.getFormattedMessage().contains("forged")),
                "The text of the remote peer should be in the log");
        for (ILoggingEvent event : events) {
            assertEquals(CONTROL_CHARACTER.matcher(event.getFormattedMessage()).replaceAll("?"),
                    event.getFormattedMessage());
            for (IThrowableProxy e = event.getThrowableProxy(); e != null; e = e.getCause()) {
                assertFalse(e.getMessage() != null && CONTROL_CHARACTER.matcher(e.getMessage()).find(), e.getMessage());
            }
        }
    }

    @UpnpService(serviceId = @UpnpServiceId("Test"), serviceType = @UpnpServiceType("Test"))
    public static class TestService {

        @UpnpStateVariable(sendEvents = false)
        private boolean enabled;

        @UpnpStateVariable(sendEvents = false)
        private URI link;

        @UpnpStateVariable(sendEvents = false)
        private UnsignedIntegerFourBytes level;

        @UpnpAction
        public void setEnabled(@UpnpInputArgument(name = "Enabled") boolean enabled) {
            this.enabled = enabled;
        }

        @UpnpAction
        public void setLink(@UpnpInputArgument(name = "Link") URI link) {
            this.link = link;
        }

        @UpnpAction
        public void setLevel(@UpnpInputArgument(name = "Level") UnsignedIntegerFourBytes level) {
            this.level = level;
        }
    }
}
