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

import java.net.URI;
import java.net.URL;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.util.URIUtil;

/**
 * Tests RetrieveRemoteDescriptors for a device whose UDN is that of an embedded device of a registered device graph.
 */
class RetrieveRemoteDescriptorsEmbeddedUdnTest {

    @Test
    void rootDeviceOfAnotherHostIsDescribedAlthoughAGraphEmbedsItsUdn() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        try {
            RemoteDevice graph = SampleData.createRemoteDevice();
            upnpService.getRegistry().addDevice(graph);

            // A root device on another host announces itself with the UDN of the first embedded device
            URL location = URIUtil.createAbsoluteURL(SampleData.getSecondLocalBaseURL(),
                    URI.create("/dev/MY-DEVICE-456/desc"));
            RemoteDevice announced = new RemoteDevice(
                    new RemoteDeviceIdentity(graph.getEmbeddedDevices()[0].getIdentity().getUdn(), 1800, location, null,
                            SampleData.getSecondLocalBaseAddress()));
            new RetrieveRemoteDescriptors(upnpService, announced).run();

            List<StreamRequestMessage> sent = upnpService.getRouter().getSentStreamRequestMessages();
            assertEquals(1, sent.size());
            assertEquals(location.toURI(), sent.get(0).getUri());
        } finally {
            upnpService.shutdown();
        }
    }

    @Test
    void embeddedDeviceAnnouncedAtTheLocationOfItsRegisteredGraphIsNotDescribedAgain() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        try {
            RemoteDevice graph = SampleData.createRemoteDevice();
            upnpService.getRegistry().addDevice(graph);

            // Embedded devices are announced with the descriptor location of their root device
            RemoteDevice announced = new RemoteDevice(new RemoteDeviceIdentity(
                    graph.getEmbeddedDevices()[0].getIdentity().getUdn(), graph.getIdentity()));
            new RetrieveRemoteDescriptors(upnpService, announced).run();

            assertEquals(List.of(), upnpService.getRouter().getSentStreamRequestMessages());
        } finally {
            upnpService.shutdown();
        }
    }
}
