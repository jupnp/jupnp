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

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.data.SampleDeviceRoot;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.Namespace;
import org.jupnp.model.NetworkAddress;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.RemoteGENASubscription;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.header.CallbackHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.protocol.sync.ReceivingEvent;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * @author Christian Bauer
 */
class ProtocolFactoryTest {

    @Test
    void noSyncProtocol() {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        assertThrows(ProtocolCreationException.class,
                () -> upnpService.getProtocolFactory().createReceivingSync(new StreamRequestMessage(
                        UpnpRequest.Method.NOTIFY, URI.create("/dev/1234/upnp-org/SwitchPower/invalid"), "")));
    }

    @Test
    void receivingEvent() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        StreamRequestMessage message = new StreamRequestMessage(UpnpRequest.Method.NOTIFY,
                URI.create("/dev/1234/upnp-org/SwitchPower" + Namespace.EVENTS + Namespace.CALLBACK_FILE), "");
        ReceivingSync protocol = upnpService.getProtocolFactory().createReceivingSync(message);
        assertInstanceOf(ReceivingEvent.class, protocol);

        // TODO: UPNP VIOLATION: Onkyo devices send event messages with trailing garbage characters
        // dev/1234/svc/upnp-org/MyService/event/callback192%2e168%2e10%2e38
        message = new StreamRequestMessage(UpnpRequest.Method.NOTIFY, URI.create(
                "/dev/1234/upnp-org/SwitchPower" + Namespace.EVENTS + Namespace.CALLBACK_FILE + "192%2e168%2e10%2e38"),
                "");
        protocol = upnpService.getProtocolFactory().createReceivingSync(message);
        assertInstanceOf(ReceivingEvent.class, protocol);
    }

    @Test
    void receivingEventWithLineBreakInPathIsLoggedOnOneLine() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        Logger logger = (Logger) LoggerFactory.getLogger(ProtocolFactory.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            StreamRequestMessage message = new StreamRequestMessage(UpnpRequest.Method.NOTIFY,
                    URI.create("/dev/1234/upnp-org/SwitchPower" + Namespace.EVENTS + Namespace.CALLBACK_FILE
                            + "%0d%0aforged%20log%20line"),
                    "");
            ReceivingSync protocol = upnpService.getProtocolFactory().createReceivingSync(message);
            assertInstanceOf(ReceivingEvent.class, protocol);
        } finally {
            logger.detachAppender(appender);
        }

        assertEquals(1, appender.list.size());
        assertEquals("Fixing trailing garbage in event message path: /dev/1234/upnp-org/SwitchPower" + Namespace.EVENTS
                + Namespace.CALLBACK_FILE + "??forged log line", appender.list.get(0).getFormattedMessage());
    }

    @Test
    void eventCallbackAddressFacesDevice() throws Exception {
        InetAddress facingDevice = InetAddress.getByName("127.0.0.1");
        InetAddress otherNetwork = InetAddress.getByName("172.17.0.1");
        InetAddress thirdNetwork = InetAddress.getByName("192.168.99.1");

        final List<InetAddress> streamServers = new ArrayList<>();
        MockUpnpService upnpService = new MockUpnpService() {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public List<NetworkAddress> getActiveStreamServers(InetAddress preferredAddress) {
                        // Like RouterImpl: only the preferred address if a stream server is bound to it
                        List<NetworkAddress> addresses = new ArrayList<>();
                        for (InetAddress streamServer : streamServers) {
                            if (!streamServers.contains(preferredAddress) || streamServer.equals(preferredAddress)) {
                                addresses.add(new NetworkAddress(streamServer, 8081));
                            }
                        }
                        return addresses;
                    }
                };
            }
        };
        upnpService.startup();

        // The device is at 127.0.0.1, the SSDP datagram that announced it had a source address of another network
        RemoteDevice device = SampleData.createRemoteDevice(new RemoteDeviceIdentity(SampleDeviceRoot.getRootUDN(),
                1800, SampleDeviceRoot.getDeviceDescriptorURL(), null, otherNetwork));
        RemoteGENASubscription subscription = new RemoteGENASubscription(SampleData.getFirstService(device), 1800) {
            @Override
            public void failed(UpnpResponse responseStatus) {
            }

            @Override
            public void ended(CancelReason reason, UpnpResponse responseStatus) {
            }

            @Override
            public void eventsMissed(int numberOfMissedEvents) {
            }

            @Override
            public void established() {
            }

            @Override
            public void eventReceived() {
            }

            @Override
            public void invalidMessage(UnsupportedDataException e) {
            }
        };

        streamServers.addAll(List.of(otherNetwork, facingDevice));
        List<URL> callbackURLs = getCallbackURLs(upnpService, subscription);
        assertEquals(1, callbackURLs.size());
        assertEquals(facingDevice.getHostAddress(), callbackURLs.get(0).getHost());

        // No stream server on the address that faces the device, the address of its discovery is the best guess
        streamServers.clear();
        streamServers.addAll(List.of(thirdNetwork, otherNetwork));
        callbackURLs = getCallbackURLs(upnpService, subscription);
        assertEquals(1, callbackURLs.size());
        assertEquals(otherNetwork.getHostAddress(), callbackURLs.get(0).getHost());
    }

    private List<URL> getCallbackURLs(MockUpnpService upnpService, RemoteGENASubscription subscription)
            throws Exception {
        return upnpService.getProtocolFactory().createSendingSubscribe(subscription).getInputMessage().getHeaders()
                .getFirstHeader(UpnpHeader.Type.CALLBACK, CallbackHeader.class).getValue();
    }
}
