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

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.UpnpHeaders;
import org.jupnp.model.message.UpnpMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.header.*;
import org.jupnp.model.types.DeviceType;
import org.jupnp.model.types.NamedDeviceType;
import org.jupnp.model.types.NamedServiceType;
import org.jupnp.model.types.ServiceType;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDAServiceType;
import org.jupnp.util.MimeType;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class HeaderParsingTest {

    @ParameterizedTest
    @EnumSource(UpnpHeader.Type.class)
    void newInstanceWithoutValueCreatesFirstHeaderType(UpnpHeader.Type type) {
        UpnpHeader header = UpnpHeader.newInstance(type, null);
        assertSame(type.getHeaderTypes()[0], header.getClass());
        assertNotSame(header, UpnpHeader.newInstance(type, null));
    }

    @ParameterizedTest
    @MethodSource("headersWithMultipleTypes")
    void newInstanceCreatesFirstHeaderTypeThatAcceptsValue(UpnpHeader.Type type, String value,
            Class<? extends UpnpHeader> expected) {
        UpnpHeader header = UpnpHeader.newInstance(type, value);
        assertSame(expected, header.getClass());
        assertEquals(value, header.getString());
        assertTrue(type.isValidHeaderType(expected));
    }

    static Stream<Arguments> headersWithMultipleTypes() {
        String udn = "uuid:MY-UUID-1234";
        String udaDevice = "urn:schemas-upnp-org:device:MyDevice:1";
        String udaService = "urn:schemas-upnp-org:service:MyService:1";
        String device = "urn:foo-bar:device:MyDevice:1";
        String service = "urn:foo-bar:service:MyService:1";
        return Stream.of( //
                Arguments.of(UpnpHeader.Type.USN, udn + "::upnp:rootdevice", USNRootDeviceHeader.class),
                Arguments.of(UpnpHeader.Type.USN, udn + "::" + device, DeviceUSNHeader.class),
                Arguments.of(UpnpHeader.Type.USN, udn + "::" + service, ServiceUSNHeader.class),
                Arguments.of(UpnpHeader.Type.USN, udn, UDNHeader.class),
                Arguments.of(UpnpHeader.Type.NT, "upnp:rootdevice", RootDeviceHeader.class),
                Arguments.of(UpnpHeader.Type.NT, udaDevice, UDADeviceTypeHeader.class),
                Arguments.of(UpnpHeader.Type.NT, udaService, UDAServiceTypeHeader.class),
                Arguments.of(UpnpHeader.Type.NT, device, DeviceTypeHeader.class),
                Arguments.of(UpnpHeader.Type.NT, service, ServiceTypeHeader.class),
                Arguments.of(UpnpHeader.Type.NT, udn, UDNHeader.class),
                Arguments.of(UpnpHeader.Type.NT, "upnp:event", NTEventHeader.class),
                Arguments.of(UpnpHeader.Type.ST, "ssdp:all", STAllHeader.class),
                Arguments.of(UpnpHeader.Type.ST, "upnp:rootdevice", RootDeviceHeader.class),
                Arguments.of(UpnpHeader.Type.ST, udaDevice, UDADeviceTypeHeader.class),
                Arguments.of(UpnpHeader.Type.ST, udaService, UDAServiceTypeHeader.class),
                Arguments.of(UpnpHeader.Type.ST, device, DeviceTypeHeader.class),
                Arguments.of(UpnpHeader.Type.ST, service, ServiceTypeHeader.class),
                Arguments.of(UpnpHeader.Type.ST, udn, UDNHeader.class));
    }

    @Test
    void headersAreReturnedByType() {
        UpnpHeaders headers = new UpnpHeaders();
        headers.add("ST", "ssdp:all");
        headers.add("ST", "upnp:rootdevice");

        assertInstanceOf(STAllHeader.class, headers.getFirstHeader(UpnpHeader.Type.ST));
        assertInstanceOf(RootDeviceHeader.class, headers.getFirstHeader(UpnpHeader.Type.ST, RootDeviceHeader.class));
        assertNull(headers.getFirstHeader(UpnpHeader.Type.ST, UDNHeader.class));
        assertNull(headers.getFirstHeader(UpnpHeader.Type.NT));
        assertNull(headers.getFirstHeader(UpnpHeader.Type.NT, RootDeviceHeader.class));
        assertEquals(0, headers.getAsArray(UpnpHeader.Type.NT).length);

        UpnpHeader[] array = headers.getAsArray(UpnpHeader.Type.ST);
        assertEquals(2, array.length);
        array[0] = null;
        assertInstanceOf(STAllHeader.class, headers.getFirstHeader(UpnpHeader.Type.ST));
    }

    @Test
    void headerTypesAreInParsingOrder() {
        assertArrayEquals(new Class[] { USNRootDeviceHeader.class, DeviceUSNHeader.class, ServiceUSNHeader.class,
                UDNHeader.class }, UpnpHeader.Type.USN.getHeaderTypes());
        assertArrayEquals(
                new Class[] { RootDeviceHeader.class, UDADeviceTypeHeader.class, UDAServiceTypeHeader.class,
                        DeviceTypeHeader.class, ServiceTypeHeader.class, UDNHeader.class, NTEventHeader.class },
                UpnpHeader.Type.NT.getHeaderTypes());
        assertArrayEquals(
                new Class[] { STAllHeader.class, RootDeviceHeader.class, UDADeviceTypeHeader.class,
                        UDAServiceTypeHeader.class, DeviceTypeHeader.class, ServiceTypeHeader.class, UDNHeader.class },
                UpnpHeader.Type.ST.getHeaderTypes());
    }

    @Test
    void parseContentTypeHeader() {
        ContentTypeHeader header = new ContentTypeHeader(MimeType.valueOf("foo/bar;charset=\"utf-8\""));
        assertEquals("foo/bar;charset=\"utf-8\"", header.getString());
    }

    @Test
    void parseDeviceType() {
        DeviceType deviceType = DeviceType.valueOf("urn:foo-bar:device:MyDeviceType:123");
        assertEquals("foo-bar", deviceType.getNamespace());
        assertEquals("MyDeviceType", deviceType.getType());
        assertEquals(123, deviceType.getVersion());
    }

    @Test
    void parseUDADeviceType() {
        UDADeviceType deviceType = (UDADeviceType) DeviceType.valueOf("urn:schemas-upnp-org:device:MyDeviceType:123");
        assertEquals("MyDeviceType", deviceType.getType());
        assertEquals(123, deviceType.getVersion());
    }

    @Test
    void parseInvalidDeviceTypeHeader() {
        DeviceTypeHeader header = new DeviceTypeHeader();
        header.setString("urn:foo-bar:device:!@#:123");
        assertEquals("foo-bar", header.getValue().getNamespace());
        assertEquals("---", header.getValue().getType());
        assertEquals(123, header.getValue().getVersion());
        assertEquals("urn:foo-bar:device:---:123", header.getString());
    }

    @Test
    void parseDeviceTypeHeaderURI() {
        DeviceTypeHeader header = new DeviceTypeHeader(URI.create("urn:schemas-upnp-org:device:MyDeviceType:123"));
        assertEquals("schemas-upnp-org", header.getValue().getNamespace());
        assertEquals("MyDeviceType", header.getValue().getType());
        assertEquals(123, header.getValue().getVersion());
        assertEquals("urn:schemas-upnp-org:device:MyDeviceType:123", header.getString());
    }

    @Test
    void parseDeviceUSNHeader() {
        DeviceUSNHeader header = new DeviceUSNHeader();
        header.setString("uuid:MY-DEVICE-123::urn:schemas-upnp-org:device:MY-DEVICE-TYPE:1");
        assertEquals("MY-DEVICE-123", header.getValue().getUdn().getIdentifierString());
        assertInstanceOf(UDADeviceType.class, header.getValue().getDeviceType());
    }

    @Test
    void parseDeviceUSNHeaderStatic() {
        DeviceUSNHeader header = new DeviceUSNHeader(
                NamedDeviceType.valueOf("uuid:MY-DEVICE-123::urn:schemas-upnp-org:device:MY-DEVICE-TYPE:1"));
        assertEquals("MY-DEVICE-123", header.getValue().getUdn().getIdentifierString());
        assertInstanceOf(UDADeviceType.class, header.getValue().getDeviceType());
    }

    @Test
    void parseDeviceUSNHeaderWithTrailingDelimiter() {
        DeviceUSNHeader header = new DeviceUSNHeader();
        header.setString("uuid:MY-DEVICE-123::urn:schemas-upnp-org:device:MY-DEVICE-TYPE:1::");
        assertEquals("uuid:MY-DEVICE-123::urn:schemas-upnp-org:device:MY-DEVICE-TYPE:1", header.getString());
    }

    @Test
    void parseInvalidDeviceUSNHeader() {
        DeviceUSNHeader header = new DeviceUSNHeader();
        assertThrows(InvalidHeaderException.class,
                () -> header.setString("uuid:MY-DEVICE-123--urn:schemas-upnp-org:device:MY-DEVICE-TYPE:1"));
    }

    @Test
    void parseInvalidEXTHeader() {
        EXTHeader header = new EXTHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("MUST BE EMPTY STRING"));
    }

    @Test
    void parseHostHeaderConstructor() {
        HostHeader header = new HostHeader("foo.bar", 1234);
        assertEquals("foo.bar", header.getValue().getHost());
        assertEquals(1234, header.getValue().getPort());

        header = new HostHeader(1234);
        assertEquals(Constants.IPV4_UPNP_MULTICAST_GROUP, header.getValue().getHost());
        assertEquals(1234, header.getValue().getPort());
    }

    @Test
    void parseHostHeader() {
        HostHeader header = new HostHeader();
        assertEquals(Constants.IPV4_UPNP_MULTICAST_GROUP, header.getValue().getHost());
        assertEquals(Constants.UPNP_MULTICAST_PORT, header.getValue().getPort());

        header = new HostHeader();
        header.setString("foo.bar:1234");
        assertEquals("foo.bar", header.getValue().getHost());
        assertEquals(1234, header.getValue().getPort());

        header = new HostHeader();
        header.setString("foo.bar");
        assertEquals("foo.bar", header.getValue().getHost());
        assertEquals(Constants.UPNP_MULTICAST_PORT, header.getValue().getPort());

        header = new HostHeader();
        header.setString("[ff02::c]:1900");
        assertEquals("[ff02::c]", header.getValue().getHost());
        assertEquals(Constants.UPNP_MULTICAST_PORT, header.getValue().getPort());
    }

    @Test
    void parseInvalidHostHeader() {
        HostHeader header = new HostHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("foo.bar:abc"));
    }

    @Test
    void parseInvalidLocationHeader() {
        LocationHeader header = new LocationHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("this://is.not...a valid URL"));
    }

    @Test
    void parseLocationHeaderWithOtherScheme() {
        LocationHeader header = new LocationHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("file:///foo/desc.xml"));
        assertThrows(InvalidHeaderException.class, () -> header.setString("jar:file:/foo.jar!/desc.xml"));
        assertThrows(InvalidHeaderException.class, () -> header.setString("ftp://10.0.0.1/desc.xml"));
        assertNull(UpnpHeader.newInstance(UpnpHeader.Type.LOCATION, "x1:x"));

        header.setString("HTTP://10.0.0.1:8080/desc.xml");
        assertEquals("http://10.0.0.1:8080/desc.xml", header.getValue().toString());
    }

    @Test
    void parseInvalidMANHeader() {
        MANHeader header = new MANHeader("abc");
        assertThrows(InvalidHeaderException.class, () -> header.setString("\"foo.bar\"; ns = baz"));
    }

    @Test
    void parseMANHeaderNoNS() {
        MANHeader header = new MANHeader("abc");
        header.setString("\"foo.bar\"");
        assertEquals("foo.bar", header.getValue());
        assertNull(header.getNamespace());
        assertEquals("\"foo.bar\"", header.getString());
    }

    @Test
    void parseMANHeaderNS() {
        MANHeader header = new MANHeader("abc");
        header.setString("\"foo.bar\"; ns =12");
        assertEquals("foo.bar", header.getValue());
        assertEquals("12", header.getNamespace());
        assertEquals("\"foo.bar\"; ns=12", header.getString());
    }

    @Test
    void parseMaxAgeHeader() {
        MaxAgeHeader header = new MaxAgeHeader();
        header.setString("max-age=1234, foobar=baz");
        assertEquals(1234, header.getValue());
    }

    @Test
    void parseMaxAgeHeaderOutOfIntRange() {
        // A max-age that does not fit into an int must not make the header (and thereby the advertisement of the
        // device) unusable, the default applies
        UpnpHeader header = UpnpHeader.newInstance(UpnpHeader.Type.MAX_AGE, "max-age=99999999999");
        assertInstanceOf(MaxAgeHeader.class, header);
        assertEquals(Constants.MIN_ADVERTISEMENT_AGE_SECONDS, header.getValue());
    }

    @Test
    void parseInvalidMaxAgeHeader() {
        MaxAgeHeader header = new MaxAgeHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("max-foo=123"));
    }

    @Test
    void parseMXHeader() {
        MXHeader header = new MXHeader();
        header.setString("111");
        assertEquals(111, header.getValue());

        header = new MXHeader();
        header.setString("123");
        assertEquals(MXHeader.DEFAULT_VALUE, header.getValue());
    }

    @Test
    void parseInvalidMXHeader() {
        MXHeader header = new MXHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("abc"));
    }

    @Test
    void parseInvalidNTSHeader() {
        NTSHeader header = new NTSHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("foo"));
    }

    @Test
    void parseInvalidRootDeviceHeader() {
        RootDeviceHeader header = new RootDeviceHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("upnp:foodevice"));
    }

    @Test
    void parseServerHeader() {
        ServerHeader header = new ServerHeader();
        header.setString("foo/1 UPnP/1.1 bar/2");
        assertEquals("foo", header.getValue().getOsName());
        assertEquals("1", header.getValue().getOsVersion());
        assertEquals("bar", header.getValue().getProductName());
        assertEquals("2", header.getValue().getProductVersion());
        assertEquals(1, header.getValue().getMajorVersion());
        assertEquals(1, header.getValue().getMinorVersion());

        // Commas...
        header = new ServerHeader();
        header.setString("foo/1, UPnP/1.1, bar/2");
        assertEquals("foo", header.getValue().getOsName());
        assertEquals("1", header.getValue().getOsVersion());
        assertEquals("bar", header.getValue().getProductName());
        assertEquals("2", header.getValue().getProductVersion());
        assertEquals(1, header.getValue().getMajorVersion());
        assertEquals(1, header.getValue().getMinorVersion());

        // Whitespace in tokens
        header = new ServerHeader();
        header.setString("foo baz/1 UPnP/1.1 bar abc/2");
        assertEquals("foo baz", header.getValue().getOsName());
        assertEquals("1", header.getValue().getOsVersion());
        assertEquals("bar abc", header.getValue().getProductName());
        assertEquals("2", header.getValue().getProductVersion());
        assertEquals(1, header.getValue().getMajorVersion());
        assertEquals(1, header.getValue().getMinorVersion());

        // Commas and whitespace!
        header = new ServerHeader();
        header.setString("foo baz/1, UPnP/1.1, bar abc/2");
        assertEquals("foo baz", header.getValue().getOsName());
        assertEquals("1", header.getValue().getOsVersion());
        assertEquals("bar abc", header.getValue().getProductName());
        assertEquals("2", header.getValue().getProductVersion());
        assertEquals(1, header.getValue().getMajorVersion());
        assertEquals(1, header.getValue().getMinorVersion());

        // Absolutely not valid!
        header = new ServerHeader();
        header.setString("foo/1 UPnP/1.");
        assertEquals(ServerClientTokens.UNKNOWN_PLACEHOLDER, header.getValue().getOsName());
        assertEquals(ServerClientTokens.UNKNOWN_PLACEHOLDER, header.getValue().getOsVersion());
        assertEquals(ServerClientTokens.UNKNOWN_PLACEHOLDER, header.getValue().getProductName());
        assertEquals(ServerClientTokens.UNKNOWN_PLACEHOLDER, header.getValue().getProductVersion());
        assertEquals(1, header.getValue().getMajorVersion());
        assertEquals(0, header.getValue().getMinorVersion()); // Assume UDA 1.0
    }

    @Test
    void parseInvalidServerHeader() {
        ServerHeader header = new ServerHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("foo/1 baz/123 bar/2"));
    }

    @Test
    void parseServiceType() {
        ServiceType serviceType = ServiceType.valueOf("urn:foo-bar:service:MyServiceType:123");
        assertEquals("foo-bar", serviceType.getNamespace());
        assertEquals("MyServiceType", serviceType.getType());
        assertEquals(123, serviceType.getVersion());
    }

    @Test
    void parseUDAServiceType() {
        UDAServiceType serviceType = (UDAServiceType) ServiceType
                .valueOf("urn:schemas-upnp-org:service:MyServiceType:123");
        assertEquals("MyServiceType", serviceType.getType());
        assertEquals(123, serviceType.getVersion());
    }

    @Test
    void parseInvalidServiceTypeHeader() {
        ServiceTypeHeader header = new ServiceTypeHeader();
        header.setString("urn:foo-bar:service:!@#:123");
        assertEquals("foo-bar", header.getValue().getNamespace());
        assertEquals("---", header.getValue().getType());
        assertEquals(123, header.getValue().getVersion());
        assertEquals("urn:foo-bar:service:---:123", header.getString());
    }

    @Test
    void parseServiceTypeHeaderURI() {
        ServiceTypeHeader header = new ServiceTypeHeader(URI.create("urn:schemas-upnp-org:service:MyServiceType:123"));
        assertEquals("schemas-upnp-org", header.getValue().getNamespace());
        assertEquals("MyServiceType", header.getValue().getType());
        assertEquals(123, header.getValue().getVersion());
        assertEquals("urn:schemas-upnp-org:service:MyServiceType:123", header.getString());
    }

    @Test
    void parseServiceUSNHeader() {
        ServiceUSNHeader header = new ServiceUSNHeader();
        header.setString("uuid:MY-SERVICE-123::urn:schemas-upnp-org:service:MY-SERVICE-TYPE:1");
        assertEquals("MY-SERVICE-123", header.getValue().getUdn().getIdentifierString());
        assertInstanceOf(UDAServiceType.class, header.getValue().getServiceType());
    }

    @Test
    void parseServiceUSNHeaderStatic() {
        ServiceUSNHeader header = new ServiceUSNHeader(
                NamedServiceType.valueOf("uuid:MY-SERVICE-123::urn:schemas-upnp-org:service:MY-SERVICE-TYPE:1"));
        assertEquals("MY-SERVICE-123", header.getValue().getUdn().getIdentifierString());
        assertInstanceOf(UDAServiceType.class, header.getValue().getServiceType());
    }

    @Test
    void parseServiceUSNHeaderWithTrailingDelimiter() {
        ServiceUSNHeader header = new ServiceUSNHeader();
        header.setString("uuid:MY-SERVICE-123::urn:schemas-upnp-org:service:MY-SERVICE-TYPE:1::");
        assertEquals("uuid:MY-SERVICE-123::urn:schemas-upnp-org:service:MY-SERVICE-TYPE:1", header.getString());
    }

    @Test
    void parseInvalidServiceUSNHeader() {
        ServiceUSNHeader header = new ServiceUSNHeader();
        assertThrows(InvalidHeaderException.class,
                () -> header.setString("uuid:MY-SERVICE-123--urn:schemas-upnp-org:service:MY-SERVICE-TYPE:1"));
    }

    @Test
    void parseInvalidSTAllHeader() {
        STAllHeader header = new STAllHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("ssdp:foo"));
    }

    @Test
    void parseInvalidUDADeviceTypeHeader() {
        UDADeviceTypeHeader header = new UDADeviceTypeHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("urn:foo-bar:device:!@#:123"));
    }

    @Test
    void parseUDADeviceTypeHeaderURI() {
        UDADeviceTypeHeader header = new UDADeviceTypeHeader(
                URI.create("urn:schemas-upnp-org:device:MyDeviceType:123"));
        assertEquals("schemas-upnp-org", header.getValue().getNamespace());
        assertEquals("MyDeviceType", header.getValue().getType());
        assertEquals(123, header.getValue().getVersion());
        assertEquals("urn:schemas-upnp-org:device:MyDeviceType:123", header.getString());
    }

    @Test
    void parseInvalidUDAServiceTypeHeader() {
        UDAServiceTypeHeader header = new UDAServiceTypeHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("urn:foo-bar:service:!@#:123"));
    }

    @Test
    void parseUDAServiceTypeHeaderURI() {
        UDAServiceTypeHeader header = new UDAServiceTypeHeader(
                URI.create("urn:schemas-upnp-org:service:MyServiceType:123"));
        assertEquals("schemas-upnp-org", header.getValue().getNamespace());
        assertEquals("MyServiceType", header.getValue().getType());
        assertEquals(123, header.getValue().getVersion());
        assertEquals("urn:schemas-upnp-org:service:MyServiceType:123", header.getString());
    }

    @Test
    void parseUDNHeader() {
        UDNHeader header = new UDNHeader();
        header.setString("uuid:MY-UUID-1234");
        assertEquals("MY-UUID-1234", header.getValue().getIdentifierString());
    }

    @Test
    void parseInvalidUDNHeaderPrefix() {
        UDNHeader header = new UDNHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("MY-UUID-1234"));
    }

    @Test
    void parseInvalidUDNHeaderURN() {
        UDNHeader header = new UDNHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("uuid:MY-UUID-1234::urn:foo-bar:baz"));
    }

    @Test
    void parseInvalidUSNRootDeviceHeader() {
        USNRootDeviceHeader header = new USNRootDeviceHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("uuid:MY-UUID-1234::upnp:rootfoo"));
    }

    @Test
    void parseSoapActionHeader() {
        SoapActionHeader header = new SoapActionHeader(
                URI.create("urn:schemas-upnp-org:service:MyServiceType:1#MyAction"));
        assertEquals("schemas-upnp-org", header.getValue().getServiceType().getNamespace());
        assertEquals("MyServiceType", header.getValue().getServiceType().getType());
        assertEquals(1, header.getValue().getServiceType().getVersion());
        assertEquals("MyAction", header.getValue().getActionName());
        assertEquals("\"urn:schemas-upnp-org:service:MyServiceType:1#MyAction\"", header.getString());
    }

    @Test
    void parseSoapActionHeaderString() {
        SoapActionHeader header = new SoapActionHeader();
        header.setString("\"urn:schemas-upnp-org:service:MyServiceType:1#MyAction\"");
        assertEquals("schemas-upnp-org", header.getValue().getServiceType().getNamespace());
        assertEquals("MyServiceType", header.getValue().getServiceType().getType());
        assertEquals(1, header.getValue().getServiceType().getVersion());
        assertEquals("MyAction", header.getValue().getActionName());
        assertEquals("\"urn:schemas-upnp-org:service:MyServiceType:1#MyAction\"", header.getString());
    }

    @Test
    void parseSoapActionHeaderQueryString() {
        SoapActionHeader header = new SoapActionHeader();
        header.setString("\"urn:schemas-upnp-org:control-1-0#QueryStateVariable\"");
        assertNull(header.getValue().getServiceType());
        assertEquals("control-1-0", header.getValue().getType());
        assertNull(header.getValue().getVersion());
        assertEquals("QueryStateVariable", header.getValue().getActionName());
        assertEquals("\"urn:schemas-upnp-org:control-1-0#QueryStateVariable\"", header.getString());
    }

    @Test
    void parseEventSequenceHeaderString() {
        EventSequenceHeader header = new EventSequenceHeader();
        header.setString("0");
        assertEquals(0L, header.getValue().getValue());
        header.setString("001");
        assertEquals(1L, header.getValue().getValue());
        header.setString("123");
        assertEquals(123L, header.getValue().getValue());
    }

    @Test
    void parseTimeoutHeaderString() {
        TimeoutHeader header = new TimeoutHeader();
        header.setString("Second-123");
        assertEquals(123, header.getValue());
        header.setString("Second-infinite");
        assertEquals(TimeoutHeader.INFINITE_VALUE, header.getValue());
    }

    @Test
    void parseCallbackHeaderString() {
        CallbackHeader header = new CallbackHeader();
        header.setString("<http://127.0.0.1/foo>");
        assertEquals(1, header.getValue().size());
        assertEquals("http://127.0.0.1/foo", header.getValue().get(0).toString());

        header.setString("<http://127.0.0.1/foo><http://127.0.0.1/bar>");
        assertEquals(2, header.getValue().size());
        assertEquals("http://127.0.0.1/foo", header.getValue().get(0).toString());
        assertEquals("http://127.0.0.1/bar", header.getValue().get(1).toString());

        header.setString("<http://127.0.0.1/foo> <http://127.0.0.1/bar>");
        assertEquals(2, header.getValue().size());
        assertEquals("http://127.0.0.1/foo", header.getValue().get(0).toString());
        assertEquals("http://127.0.0.1/bar", header.getValue().get(1).toString());
    }

    @Test
    void parseInvalidCallbackHeaderString() {
        CallbackHeader header = new CallbackHeader();
        header.setString("<http://127.0.0.1/foo> <ftp://127.0.0.1/bar>");
        assertEquals(1, header.getValue().size());
        assertEquals("http://127.0.0.1/foo", header.getValue().get(0).toString());
    }

    @Test
    void parseInvalidCallbackHeaderStringWithoutWarnings() {
        Logger logger = (Logger) LoggerFactory.getLogger(CallbackHeader.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            // Invalid percent escapes are accepted by URL and rejected by URI.
            CallbackHeader header = new CallbackHeader();
            header.setString("<http://127.0.0.1/foo>" + "<http://127.0.0.1/bad%zz>".repeat(3)
                    + "<ftp://127.0.0.1/bar>".repeat(3));
            assertEquals(1, header.getValue().size());
            assertEquals("http://127.0.0.1/foo", header.getValue().get(0).toString());
            assertTrue(appender.list.stream().noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.DEBUG)));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void parseSubscriptionIdHeaderString() {
        SubscriptionIdHeader header = new SubscriptionIdHeader();
        header.setString("uuid:123-123-123-123");
        assertEquals("uuid:123-123-123-123", header.getValue());
    }

    @Test
    void parseInvalidSubscriptionIdHeaderString() {
        SubscriptionIdHeader header = new SubscriptionIdHeader();
        assertThrows(InvalidHeaderException.class, () -> header.setString("abc:123-123-123-123"));
    }

    @Test
    void parseInterfaceMacAddress() {
        InterfaceMacHeader header = new InterfaceMacHeader("00:17:ab:e9:65:a0");
        assertEquals(6, header.getValue().length);
        assertEquals("00:17:AB:E9:65:A0", header.getString().toUpperCase(Locale.ENGLISH));
    }

    @Test
    void parseRange() {
        RangeHeader header = new RangeHeader("bytes=1539686400-1540210688");
        assertEquals(1539686400L, header.getValue().getFirstByte());
        assertEquals(1540210688L, header.getValue().getLastByte());
        assertEquals("bytes=1539686400-1540210688", header.getString());
    }

    @Test
    void parseContentRange() {
        ContentRangeHeader header = new ContentRangeHeader("bytes 1539686400-1540210688/21323123");
        assertEquals(1539686400L, header.getValue().getFirstByte());
        assertEquals(1540210688L, header.getValue().getLastByte());
        assertEquals(21323123L, header.getValue().getByteLength());
        assertEquals("bytes 1539686400-1540210688/21323123", header.getString());
    }

    @Test
    void parsePragma() {
        PragmaHeader header = new PragmaHeader("no-cache");
        assertEquals("no-cache", header.getValue().getValue());
        assertEquals("no-cache", header.getString());

        header.setString("token=value");
        assertEquals("token", header.getValue().getToken());
        assertEquals("value", header.getValue().getValue());
        assertEquals("token=value", header.getString());

        header.setString("token=\"value\"");
        assertEquals("token", header.getValue().getToken());
        assertEquals("value", header.getValue().getValue());
        assertEquals("token=\"value\"", header.getString());
    }

    @Test
    void parseHeaderValuesRejectedWithUncheckedExceptions() {
        Logger logger = (Logger) LoggerFactory.getLogger(UpnpHeader.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            // The parsers of these values fail with other exceptions than InvalidHeaderException: no header must
            // be returned (in particular not one with the default value of its class) and no error must be logged.
            // The exception is a timeout with more seconds than an int can hold: like a max-age out of range, it gets
            // the default, a subscribe or renewal response without timeout would fail the subscription
            assertNull(UpnpHeader.newInstance(UpnpHeader.Type.PRAGMA, "=\""));
            assertNull(UpnpHeader.newInstance(UpnpHeader.Type.RANGE, "bytes=a"));
            assertNull(UpnpHeader.newInstance(UpnpHeader.Type.CONTENT_RANGE, "bytes a"));
            assertNull(UpnpHeader.newInstance(UpnpHeader.Type.CONTENT_TYPE, "x"));
            UpnpHeader timeout = UpnpHeader.newInstance(UpnpHeader.Type.TIMEOUT, "Second-99999999999");
            assertInstanceOf(TimeoutHeader.class, timeout);
            assertEquals(UserConstants.DEFAULT_SUBSCRIPTION_DURATION_SECONDS, timeout.getValue());
            assertNull(UpnpHeader.newInstance(UpnpHeader.Type.EXT_IFACE_MAC, "x"));
            assertTrue(appender.list.stream().noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN)));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void parseCallbackHeaderLogsDiscardedURLWithoutStackTrace() {
        Logger logger = (Logger) LoggerFactory.getLogger(CallbackHeader.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        // Discarded URLs are only traced
        Level level = logger.getLevel();
        logger.setLevel(Level.TRACE);
        try {
            CallbackHeader header = new CallbackHeader();
            // Accepted as URL but not as URI
            header.setString("<http://127.0.0.1/a b\u2028" + "path".repeat(100) + "><http://127.0.0.1/ok>");

            assertEquals(1, header.getValue().size());
            assertEquals("http://127.0.0.1/ok", header.getValue().get(0).toString());
            assertEquals(1, appender.list.size());
            ILoggingEvent event = appender.list.get(0);
            assertEquals(Level.TRACE, event.getLevel());
            assertNull(event.getThrowableProxy());
            assertEquals(
                    "Discarding callback URL, not a valid URI on this platform: http://127.0.0.1/a b?"
                            + "path".repeat(100).substring(0, 59) + "… (Illegal character in path at index 18)",
                    event.getFormattedMessage());
        } finally {
            logger.setLevel(level);
            logger.detachAppender(appender);
        }
    }

    @Test
    void parseCallbackHeaderLimitsLoggingOfDiscardedURLs() {
        Logger logger = (Logger) LoggerFactory.getLogger(CallbackHeader.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        // Discarded URLs are only traced
        Level level = logger.getLevel();
        logger.setLevel(Level.TRACE);
        try {
            StringBuilder value = new StringBuilder("<http://127.0.0.1/ok>");
            for (int i = 0; i < 50; i++) {
                value.append("<ftp://127.0.0.1/").append(i).append("\t").append("path".repeat(100)).append(">");
            }
            CallbackHeader header = new CallbackHeader();
            header.setString(value.toString());

            assertEquals(1, header.getValue().size());
            assertEquals(4, appender.list.size());
            assertEquals(
                    "Discarding non-http callback URL: ftp://127.0.0.1/0?" + "path".repeat(100).substring(0, 62) + "…",
                    appender.list.get(0).getFormattedMessage());
            assertEquals("Discarded 47 more callback URLs", appender.list.get(3).getFormattedMessage());
        } finally {
            logger.setLevel(level);
            logger.detachAppender(appender);
        }
    }

    @Test
    void unsupportedContentTypeCharsetIsLoggedWithoutStackTrace() {
        Logger logger = (Logger) LoggerFactory.getLogger(UpnpMessage.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            StreamRequestMessage message = new StreamRequestMessage(UpnpRequest.Method.POST, URI.create("/control"));
            message.getHeaders().add(UpnpHeader.Type.CONTENT_TYPE,
                    new ContentTypeHeader(MimeType.valueOf("text/xml;charset=\"" + "x-unknown".repeat(100) + "\"")));

            assertEquals(StandardCharsets.UTF_8, message.getContentTypeCharset());
            assertEquals(1, appender.list.size());
            ILoggingEvent event = appender.list.get(0);
            assertEquals(Level.WARN, event.getLevel());
            assertNull(event.getThrowableProxy());
            assertEquals("UpnpMessage has unsupported charset '" + "x-unknown".repeat(100).substring(0, 80)
                    + "…' using UTF-8 instead", event.getFormattedMessage());
        } finally {
            logger.detachAppender(appender);
        }
    }
}
