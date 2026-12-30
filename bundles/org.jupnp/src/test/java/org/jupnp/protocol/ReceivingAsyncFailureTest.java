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

import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.message.IncomingDatagramMessage;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.protocol.async.ReceivingSearch;
import org.jupnp.registry.DefaultRegistryListener;
import org.jupnp.registry.Registry;
import org.jupnp.transport.impl.DatagramProcessorImpl;

/**
 * An asynchronous protocol handles the message of a remote host as the task of an executor. Whatever fails there must
 * not leave the task, on Android an uncaught exception ends the application.
 */
class ReceivingAsyncFailureTest {

    @Test
    void failureDoesNotLeaveAsynchronousProtocol() {
        ReceivingAsync<?> protocol = new ReceivingAsync<>(null, null) {
            @Override
            protected void execute() {
                throw new IllegalStateException("Failure of the protocol");
            }
        };
        assertDoesNotThrow(protocol::run);
    }

    @Test
    void failureWhileWaitingDoesNotLeaveAsynchronousProtocol() {
        ReceivingAsync<?> protocol = new ReceivingAsync<>(null, null) {
            @Override
            protected boolean waitBeforeExecution() {
                throw new IllegalStateException("Failure of the protocol");
            }

            @Override
            protected void execute() {
                fail("Must not be executed");
            }
        };
        assertDoesNotThrow(protocol::run);
    }

    /**
     * The search request is checked and its reply is scheduled before the protocol waits and executes.
     */
    @Test
    void failureWhileSchedulingSearchReplyDoesNotLeaveAsynchronousProtocol() throws Exception {
        byte[] datagram = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\n"
                + "ST: upnp:rootdevice\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        InetAddress address = InetAddress.getByName("127.0.0.1");
        IncomingDatagramMessage<UpnpRequest> message = new DatagramProcessorImpl().read(address,
                new DatagramPacket(datagram, datagram.length, address, 1900));
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        upnpService.getRegistry().addDevice(SampleData.createLocalDevice());
        boolean[] scheduled = new boolean[1];

        ReceivingAsync<?> protocol = new ReceivingSearch(upnpService, message) {
            @Override
            protected void scheduleReply(Runnable reply, int delayMillis) {
                scheduled[0] = true;
                throw new IllegalStateException("Failure of the protocol");
            }
        };
        assertDoesNotThrow(protocol::run);
        assertTrue(scheduled[0]);

        upnpService.shutdown();
    }

    @Test
    void failureOfSynchronousProtocolReachesTransport() {
        ReceivingSync<?, ?> protocol = new ReceivingSync<>(null,
                new StreamRequestMessage(UpnpRequest.Method.GET, URI.create("/"))) {
            @Override
            protected StreamResponseMessage executeSync() {
                throw new IllegalStateException("Failure of the protocol");
            }
        };
        assertThrows(RuntimeException.class, protocol::run);
    }

    @Test
    void searchResponseWithoutMaxAgeDoesNotUpdateKnownDevice() throws Exception {
        assertEquals(0, countUpdatesBySearchResponseWithoutMaxAge(null));
    }

    @Test
    void searchResponseWithoutMaxAgeUpdatesKnownDeviceWithConfiguredMaxAge() throws Exception {
        assertEquals(1, countUpdatesBySearchResponseWithoutMaxAge(600));
    }

    /**
     * Calls <code>execute()</code> and not <code>run()</code>, which would hide the exception.
     */
    private static int countUpdatesBySearchResponseWithoutMaxAge(Integer configuredMaxAge) throws Exception {
        MockUpnpService upnpService = new MockUpnpService(new MockUpnpServiceConfiguration() {
            @Override
            public Integer getRemoteDeviceMaxAgeSeconds() {
                return configuredMaxAge;
            }
        });
        upnpService.startup();
        RemoteDevice device = SampleData.createRemoteDevice();
        upnpService.getRegistry().addDevice(device);
        int[] updates = new int[1];
        upnpService.getRegistry().addListener(new DefaultRegistryListener() {
            @Override
            public void remoteDeviceUpdated(Registry registry, RemoteDevice device) {
                updates[0]++;
            }
        });

        byte[] datagram = ("HTTP/1.1 200 OK\r\nLOCATION: " + device.getIdentity().getDescriptorURL()
                + "\r\nEXT:\r\nST: upnp:rootdevice\r\nUSN: " + device.getIdentity().getUdn()
                + "::upnp:rootdevice\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        InetAddress address = InetAddress.getByName("127.0.0.1");
        ReceivingAsync<?> protocol = upnpService.getProtocolFactory().createReceivingAsync(new DatagramProcessorImpl()
                .read(address, new DatagramPacket(datagram, datagram.length, address, 1900)));
        protocol.execute();

        upnpService.shutdown();
        return updates[0];
    }
}
