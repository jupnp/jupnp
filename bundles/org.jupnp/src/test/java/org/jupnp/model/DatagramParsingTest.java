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

import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.jupnp.DefaultUpnpServiceConfiguration;
import org.jupnp.data.SampleData;
import org.jupnp.data.SampleDeviceRoot;
import org.jupnp.model.message.OutgoingDatagramMessage;
import org.jupnp.model.message.UpnpMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.discovery.IncomingNotificationRequest;
import org.jupnp.model.message.discovery.OutgoingNotificationRequestRootDevice;
import org.jupnp.model.message.discovery.OutgoingSearchRequest;
import org.jupnp.model.message.header.EXTHeader;
import org.jupnp.model.message.header.HostHeader;
import org.jupnp.model.message.header.InterfaceMacHeader;
import org.jupnp.model.message.header.MaxAgeHeader;
import org.jupnp.model.message.header.ServerHeader;
import org.jupnp.model.message.header.UDNHeader;
import org.jupnp.model.message.header.USNRootDeviceHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.types.NotificationSubtype;
import org.jupnp.model.types.UDN;
import org.jupnp.transport.impl.NetworkAddressFactoryImpl;
import org.jupnp.transport.spi.DatagramProcessor;
import org.jupnp.util.io.HexBin;

class DatagramParsingTest {

    @Test
    void readSource() throws Exception {
        String source = "NOTIFY * HTTP/1.1\r\n" + "HOST: 239.255.255.250:1900\r\n" + "CACHE-CONTROL: max-age=2000\r\n"
                + "LOCATION: http://localhost:0/some/path/123/desc.xml\r\n" + "X-CLING-IFACE-MAC: 00:17:ab:e9:65:a0\r\n"
                + "NT: upnp:rootdevice\r\n" + "NTS: ssdp:alive\r\n" + "EXT:\r\n" + "SERVER: foo/1 UPnP/1.0" + // FOLDED
                                                                                                              // HEADER
                                                                                                              // LINE!
                " bar/2\r\n" + "USN: " + SampleDeviceRoot.getRootUDN() + "::upnp:rootdevice\r\n\r\n";

        DatagramPacket packet = new DatagramPacket(source.getBytes(), source.getBytes().length,
                new InetSocketAddress("123.123.123.123", 1234));

        DatagramProcessor processor = new DefaultUpnpServiceConfiguration().getDatagramProcessor();

        UpnpMessage<UpnpRequest> msg = processor.read(InetAddress.getByName("127.0.0.1"), packet);

        assertEquals(UpnpRequest.Method.NOTIFY, msg.getOperation().getMethod());

        assertEquals(Constants.IPV4_UPNP_MULTICAST_GROUP,
                msg.getHeaders().getFirstHeader(UpnpHeader.Type.HOST, HostHeader.class).getValue().getHost());
        assertEquals(Constants.UPNP_MULTICAST_PORT,
                msg.getHeaders().getFirstHeader(UpnpHeader.Type.HOST, HostHeader.class).getValue().getPort());
        assertEquals(SampleDeviceRoot.getRootUDN().getIdentifierString(), msg.getHeaders()
                .getFirstHeader(UpnpHeader.Type.USN, USNRootDeviceHeader.class).getValue().getIdentifierString());
        assertEquals("2000",
                msg.getHeaders().getFirstHeader(UpnpHeader.Type.MAX_AGE, MaxAgeHeader.class).getValue().toString());
        assertEquals("foo",
                msg.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER, ServerHeader.class).getValue().getOsName());
        assertEquals("1",
                msg.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER, ServerHeader.class).getValue().getOsVersion());
        assertEquals(1, msg.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER, ServerHeader.class).getValue()
                .getMajorVersion());
        assertEquals(0, msg.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER, ServerHeader.class).getValue()
                .getMinorVersion());
        assertEquals("bar", msg.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER, ServerHeader.class).getValue()
                .getProductName());
        assertEquals("2", msg.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER, ServerHeader.class).getValue()
                .getProductVersion());

        // Doesn't belong in this message but we need to test empty header values
        assertNotNull(msg.getHeaders().getFirstHeader(UpnpHeader.Type.EXT));

        assertEquals("00:17:AB:E9:65:A0",
                msg.getHeaders().getFirstHeader(UpnpHeader.Type.EXT_IFACE_MAC, InterfaceMacHeader.class).getString());
    }

    @Test
    void readUsesOffsetAndLengthOfPacket() throws Exception {
        String before = "M-SEARCH * HTTP/1.1\r\nST: ssdp:all\r\n\r\n";
        String message = "NOTIFY * HTTP/1.1\r\nNT: upnp:rootdevice\r\nNTS: ssdp:alive\r\n";
        byte[] buffer = (before + message + "SERVER: stale/1 UPnP/1.0 data/2\r\n\r\n").getBytes();
        DatagramPacket packet = new DatagramPacket(buffer, before.length(), message.length(),
                new InetSocketAddress("123.123.123.123", 1234));

        DatagramProcessor processor = new DefaultUpnpServiceConfiguration().getDatagramProcessor();
        UpnpMessage<UpnpRequest> msg = processor.read(InetAddress.getByName("127.0.0.1"), packet);

        assertEquals(UpnpRequest.Method.NOTIFY, msg.getOperation().getMethod());
        assertEquals(2, msg.getHeaders().size());
        assertEquals("upnp:rootdevice", msg.getHeaders().getFirstHeaderString(UpnpHeader.Type.NT));
        assertEquals("ssdp:alive", msg.getHeaders().getFirstHeaderString(UpnpHeader.Type.NTS));
    }

    @Test
    void parseRoundtrip() throws Exception {
        Location location = new Location(new NetworkAddress(InetAddress.getByName("localhost"),
                NetworkAddressFactoryImpl.DEFAULT_TCP_HTTP_LISTEN_PORT, HexBin.stringToBytes("00:17:AB:E9:65:A0", ":")),
                "/some/path/123/desc/xml");

        OutgoingDatagramMessage<UpnpRequest> msg = new OutgoingNotificationRequestRootDevice(location,
                SampleData.createLocalDevice(), NotificationSubtype.ALIVE);

        msg.getHeaders().add(UpnpHeader.Type.EXT, new EXTHeader()); // Again, the empty header value

        DatagramProcessor processor = new DefaultUpnpServiceConfiguration().getDatagramProcessor();

        DatagramPacket packet = processor.write(msg);

        assertTrue(new String(packet.getData()).endsWith("\r\n\r\n"));

        UpnpMessage readMsg = processor.read(InetAddress.getByName("127.0.0.1"), packet);

        assertEquals(msg.getHeaders().getFirstHeader(UpnpHeader.Type.HOST).getString(),
                readMsg.getHeaders().getFirstHeader(UpnpHeader.Type.HOST).getString());
        assertEquals(msg.getHeaders().getFirstHeader(UpnpHeader.Type.MAX_AGE).getString(),
                readMsg.getHeaders().getFirstHeader(UpnpHeader.Type.MAX_AGE).getString());
        assertEquals(msg.getHeaders().getFirstHeader(UpnpHeader.Type.LOCATION).getString(),
                readMsg.getHeaders().getFirstHeader(UpnpHeader.Type.LOCATION).getString());
        assertEquals(msg.getHeaders().getFirstHeader(UpnpHeader.Type.NT).getString(),
                readMsg.getHeaders().getFirstHeader(UpnpHeader.Type.NT).getString());
        assertEquals(msg.getHeaders().getFirstHeader(UpnpHeader.Type.NTS).getString(),
                readMsg.getHeaders().getFirstHeader(UpnpHeader.Type.NTS).getString());
        assertEquals(msg.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER).getString(),
                readMsg.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER).getString());
        assertEquals(msg.getHeaders().getFirstHeader(UpnpHeader.Type.USN).getString(),
                readMsg.getHeaders().getFirstHeader(UpnpHeader.Type.USN).getString());
        assertNotNull(readMsg.getHeaders().getFirstHeader(UpnpHeader.Type.EXT));
    }

    @Test
    void lineBreaksInHeaderValuesDoNotStartNewHeaders() throws Exception {
        // E.g. the UDN of a remote device, as read from its descriptor
        UDN remoteUDN = new UDN("guest\r\nMX: 120\r\nST: ssdp:all\nX-Injected: true\rX-Other: true\r\n\r\nbody");

        DatagramProcessor processor = new DefaultUpnpServiceConfiguration().getDatagramProcessor();

        DatagramPacket packet = processor.write(new OutgoingSearchRequest(new UDNHeader(remoteUDN), 3));

        String data = new String(packet.getData(), StandardCharsets.US_ASCII);
        assertTrue(data.endsWith("\r\n\r\n"));
        assertEquals(data.length() - 4, data.indexOf("\r\n\r\n"));
        assertEquals(5, data.split("\r\n|\r|\n").length); // Request line and four headers

        UpnpMessage readMsg = processor.read(InetAddress.getByName("127.0.0.1"), packet);

        assertEquals(Set.of("Man", "Mx", "St", "Host"), readMsg.getHeaders().keySet());
        assertEquals(List.of("3"), readMsg.getHeaders().get("MX"));
        assertEquals(1, readMsg.getHeaders().get("ST").size());
    }

    @Test
    void readNotificationWithMaxAgeOutOfIntRange() throws Exception {
        String source = "NOTIFY * HTTP/1.1\r\n" + "HOST: 239.255.255.250:1900\r\n"
                + "CACHE-CONTROL: max-age=99999999999\r\n" + "LOCATION: http://localhost:0/some/path/123/desc.xml\r\n"
                + "NT: upnp:rootdevice\r\n" + "NTS: ssdp:alive\r\n" + "SERVER: foo/1 UPnP/1.0 bar/2\r\n" + "USN: "
                + SampleDeviceRoot.getRootUDN() + "::upnp:rootdevice\r\n\r\n";

        DatagramPacket packet = new DatagramPacket(source.getBytes(), source.getBytes().length,
                new InetSocketAddress("123.123.123.123", 1234));

        DatagramProcessor processor = new DefaultUpnpServiceConfiguration().getDatagramProcessor();

        IncomingNotificationRequest notification = new IncomingNotificationRequest(
                processor.read(InetAddress.getByName("127.0.0.1"), packet));

        // The advertisement stays usable, ReceivingNotification drops it without a max-age
        assertEquals(Constants.MIN_ADVERTISEMENT_AGE_SECONDS, notification.getMaxAge());
        assertEquals(SampleDeviceRoot.getRootUDN(), notification.getUDN());
    }
}
