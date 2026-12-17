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
package org.jupnp.ssdp;

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.jupnp.UpnpService;
import org.jupnp.data.SampleData;
import org.jupnp.data.SampleDeviceRoot;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.Constants;
import org.jupnp.model.message.IncomingDatagramMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.discovery.IncomingNotificationRequest;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.message.header.HostHeader;
import org.jupnp.model.message.header.LocationHeader;
import org.jupnp.model.message.header.MaxAgeHeader;
import org.jupnp.model.message.header.NTSHeader;
import org.jupnp.model.message.header.RootDeviceHeader;
import org.jupnp.model.message.header.UDNHeader;
import org.jupnp.model.message.header.USNRootDeviceHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.profile.RemoteClientInfo;
import org.jupnp.model.types.NotificationSubtype;
import org.jupnp.model.types.UDN;
import org.jupnp.protocol.RetrieveRemoteDescriptors;
import org.jupnp.registry.DefaultRegistryListener;
import org.jupnp.registry.Registry;

class NotifyTest {

    @Test
    void receivedByeBye() throws Exception {
        UpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        RemoteDevice rd = SampleData.createRemoteDevice();
        upnpService.getRegistry().addDevice(rd);
        assertEquals(1, upnpService.getRegistry().getRemoteDevices().size());

        IncomingNotificationRequest msg = createRequestMessage();
        msg.getHeaders().add(UpnpHeader.Type.NT, new RootDeviceHeader());
        msg.getHeaders().add(UpnpHeader.Type.NTS, new NTSHeader(NotificationSubtype.BYEBYE));
        msg.getHeaders().add(UpnpHeader.Type.USN, new USNRootDeviceHeader(rd.getIdentity().getUdn()));

        upnpService.getProtocolFactory().createReceivingAsync(msg).run();

        assertEquals(0, upnpService.getRegistry().getRemoteDevices().size());
    }

    @Test
    void receivedNoUDN() throws Exception {
        UpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        RemoteDevice rd = SampleData.createRemoteDevice();
        upnpService.getRegistry().addDevice(rd);

        assertEquals(1, upnpService.getRegistry().getRemoteDevices().size());

        IncomingNotificationRequest msg = createRequestMessage();
        msg.getHeaders().add(UpnpHeader.Type.NT, new RootDeviceHeader());
        msg.getHeaders().add(UpnpHeader.Type.NTS, new NTSHeader(NotificationSubtype.BYEBYE));
        // This is what we are testing, the missing header!
        // msg.getHeaders().add(UpnpHeader.Type.USN, new USNRootDeviceHeader(rd.getIdentity().getUdn()));

        upnpService.getProtocolFactory().createReceivingAsync(msg).run();

        // This should be unchanged from earlier state
        assertEquals(1, upnpService.getRegistry().getRemoteDevices().size());
    }

    @Test
    void receivedNoLocation() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        RemoteDevice rd = SampleData.createRemoteDevice();

        IncomingNotificationRequest msg = createRequestMessage();
        msg.getHeaders().add(UpnpHeader.Type.NTS, new NTSHeader(NotificationSubtype.ALIVE));
        msg.getHeaders().add(UpnpHeader.Type.NT, new RootDeviceHeader());
        msg.getHeaders().add(UpnpHeader.Type.USN, new USNRootDeviceHeader(rd.getIdentity().getUdn()));
        msg.getHeaders().add(UpnpHeader.Type.MAX_AGE, new MaxAgeHeader(rd.getIdentity().getMaxAgeSeconds()));
        // We test the missing header
        // msg.getHeaders().add(UpnpHeader.Type.LOCATION, new
        // LocationHeader(SampleDeviceRoot.getDeviceDescriptorURL()));

        upnpService.getProtocolFactory().createReceivingAsync(msg).run();

        Thread.sleep(100);
        assertEquals(0, upnpService.getRouter().getSentStreamRequestMessages().size());
    }

    @Test
    void receivedNoMaxAge() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        RemoteDevice rd = SampleData.createRemoteDevice();

        IncomingNotificationRequest msg = createRequestMessage();
        msg.getHeaders().add(UpnpHeader.Type.NTS, new NTSHeader(NotificationSubtype.ALIVE));
        msg.getHeaders().add(UpnpHeader.Type.NT, new RootDeviceHeader());
        msg.getHeaders().add(UpnpHeader.Type.USN, new USNRootDeviceHeader(rd.getIdentity().getUdn()));
        msg.getHeaders().add(UpnpHeader.Type.LOCATION, new LocationHeader(SampleDeviceRoot.getDeviceDescriptorURL()));
        // We test the missing header
        // msg.getHeaders().add(UpnpHeader.Type.MAX_AGE, new MaxAgeHeader(rd.getIdentity().getMaxAgeSeconds()));

        upnpService.getProtocolFactory().createReceivingAsync(msg).run();

        Thread.sleep(100);
        assertEquals(0, upnpService.getRouter().getSentStreamRequestMessages().size());
    }

    @Test
    void receivedAlreadyKnownLocalUDN() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice localDevice = SampleData.createLocalDevice();
        upnpService.getRegistry().addDevice(localDevice);

        RemoteDevice rd = SampleData.createRemoteDevice();

        IncomingNotificationRequest msg = createRequestMessage();
        msg.getHeaders().add(UpnpHeader.Type.NTS, new NTSHeader(NotificationSubtype.ALIVE));
        msg.getHeaders().add(UpnpHeader.Type.NT, new RootDeviceHeader());
        msg.getHeaders().add(UpnpHeader.Type.USN, new USNRootDeviceHeader(rd.getIdentity().getUdn()));
        msg.getHeaders().add(UpnpHeader.Type.LOCATION, new LocationHeader(SampleDeviceRoot.getDeviceDescriptorURL()));
        msg.getHeaders().add(UpnpHeader.Type.MAX_AGE, new MaxAgeHeader(rd.getIdentity().getMaxAgeSeconds()));

        upnpService.getProtocolFactory().createReceivingAsync(msg).run();

        Thread.sleep(100);
        assertEquals(0, upnpService.getRouter().getSentStreamRequestMessages().size());
    }

    @Test
    void receiveEmbeddedTriggersUpdate() throws Exception {
        UpnpService upnpService = new MockUpnpService(false, true);
        upnpService.startup();

        RemoteDevice rd = SampleData.createRemoteDevice(SampleData.createRemoteDeviceIdentity(2));
        RemoteDevice embedded = rd.getEmbeddedDevices()[0];

        upnpService.getRegistry().addDevice(rd);

        assertEquals(1, upnpService.getRegistry().getRemoteDevices().size());

        IncomingNotificationRequest msg = createRequestMessage();
        msg.getHeaders().add(UpnpHeader.Type.NTS, new NTSHeader(NotificationSubtype.ALIVE));
        msg.getHeaders().add(UpnpHeader.Type.NT, new UDNHeader(embedded.getIdentity().getUdn()));
        msg.getHeaders().add(UpnpHeader.Type.USN, new UDNHeader(embedded.getIdentity().getUdn()));
        msg.getHeaders().add(UpnpHeader.Type.LOCATION, new LocationHeader(SampleDeviceRoot.getDeviceDescriptorURL()));
        msg.getHeaders().add(UpnpHeader.Type.MAX_AGE, new MaxAgeHeader(rd.getIdentity().getMaxAgeSeconds()));

        Thread.sleep(1000);
        upnpService.getProtocolFactory().createReceivingAsync(msg).run();

        Thread.sleep(1000);
        upnpService.getProtocolFactory().createReceivingAsync(msg).run();

        Thread.sleep(1000);
        assertEquals(1, upnpService.getRegistry().getRemoteDevices().size());

        upnpService.shutdown();
    }

    @Test
    void receivedAliveAfterFailedServiceDescription() throws Exception {
        final RemoteDevice hydratedDevice = SampleData.createRemoteDevice();

        MockUpnpService upnpService = new MockUpnpService() {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public StreamResponseMessage[] getStreamResponseMessages() {
                        try {
                            StreamResponseMessage deviceDescriptor = new StreamResponseMessage(
                                    getConfiguration().getDeviceDescriptorBinderUDA10().generate(hydratedDevice,
                                            new RemoteClientInfo(), getConfiguration().getNamespace()),
                                    ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8);
                            StreamResponseMessage[] messages = new StreamResponseMessage[12];
                            // First and second retrieval: Don't return any service descriptors, make it fail
                            messages[0] = deviceDescriptor;
                            messages[4] = deviceDescriptor;
                            // Third retrieval: Return all descriptors
                            messages[8] = deviceDescriptor;
                            for (int i = 0; i < 3; i++) {
                                messages[9 + i] = new StreamResponseMessage(
                                        getConfiguration().getServiceDescriptorBinderUDA10()
                                                .generate(hydratedDevice.findServices()[i]),
                                        ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8);
                            }
                            return messages;
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    }
                };
            }
        };
        upnpService.startup();

        final List<String> events = new ArrayList<>();
        upnpService.getRegistry().addListener(new DefaultRegistryListener() {
            @Override
            public void remoteDeviceDiscoveryFailed(Registry registry, RemoteDevice device, Exception e) {
                events.add("failed");
            }

            @Override
            public void remoteDeviceAdded(Registry registry, RemoteDevice device) {
                events.add(device.isFullyHydrated() ? "added" : "added without services");
            }

            @Override
            public void remoteDeviceRemoved(Registry registry, RemoteDevice device) {
                events.add(device.isFullyHydrated() ? "removed" : "removed without services");
            }
        });

        RemoteDevice rd = new RemoteDevice(SampleData.createRemoteDeviceIdentity());
        UDN udn = rd.getIdentity().getUdn();

        // The device is added to the registry although its services could not be described
        new RetrieveRemoteDescriptors(upnpService, rd).run();
        assertEquals(4, upnpService.getRouter().getSentStreamRequestMessages().size());
        assertEquals(1, upnpService.getRegistry().getRemoteDevices().size());
        assertFalse(upnpService.getRegistry().getRemoteDevice(udn, true).isFullyHydrated());
        assertEquals(List.of("failed", "added without services"), events);

        IncomingNotificationRequest msg = createRequestMessage();
        msg.getHeaders().add(UpnpHeader.Type.NTS, new NTSHeader(NotificationSubtype.ALIVE));
        msg.getHeaders().add(UpnpHeader.Type.NT, new RootDeviceHeader());
        msg.getHeaders().add(UpnpHeader.Type.USN, new USNRootDeviceHeader(udn));
        msg.getHeaders().add(UpnpHeader.Type.LOCATION, new LocationHeader(SampleDeviceRoot.getDeviceDescriptorURL()));
        msg.getHeaders().add(UpnpHeader.Type.MAX_AGE, new MaxAgeHeader(rd.getIdentity().getMaxAgeSeconds()));

        upnpService.getProtocolFactory().createReceivingAsync(msg).run();
        assertEquals(4, upnpService.getRouter().getSentStreamRequestMessages().size());

        // A retry is throttled and this device stays registered if it fails again.
        allowDescriptorRetry(upnpService.getRegistry().getRemoteDevice(udn, true));
        upnpService.getProtocolFactory().createReceivingAsync(msg).run();
        assertEquals(8, upnpService.getRouter().getSentStreamRequestMessages().size());
        assertEquals(1, upnpService.getRegistry().getRemoteDevices().size());
        assertFalse(upnpService.getRegistry().getRemoteDevice(udn, true).isFullyHydrated());
        assertEquals(List.of("failed", "added without services"), events);

        // It is replaced as soon as its services can be described
        allowDescriptorRetry(upnpService.getRegistry().getRemoteDevice(udn, true));
        upnpService.getProtocolFactory().createReceivingAsync(msg).run();
        assertEquals(12, upnpService.getRouter().getSentStreamRequestMessages().size());
        assertEquals(1, upnpService.getRegistry().getRemoteDevices().size());
        RemoteDevice registeredDevice = upnpService.getRegistry().getRemoteDevice(udn, true);
        assertTrue(registeredDevice.isFullyHydrated());
        assertEquals(List.of("failed", "added without services", "removed without services", "added"), events);

        // From now on it is a known device
        upnpService.getProtocolFactory().createReceivingAsync(msg).run();
        assertEquals(12, upnpService.getRouter().getSentStreamRequestMessages().size());
        assertSame(registeredDevice, upnpService.getRegistry().getRemoteDevice(udn, true));
    }

    private static void allowDescriptorRetry(RemoteDevice device) {
        RemoteDevice.DescriptorRetry retry = device.getDescriptorRetry();
        device.setDescriptorRetry(
                new RemoteDevice.DescriptorRetry(System.nanoTime(), retry.nextServiceIndex, retry.describedServices));
    }

    protected IncomingNotificationRequest createRequestMessage() throws UnknownHostException {
        IncomingNotificationRequest msg = new IncomingNotificationRequest(new IncomingDatagramMessage<>(
                new UpnpRequest(UpnpRequest.Method.NOTIFY), InetAddress.getByName("127.0.0.1"),
                Constants.UPNP_MULTICAST_PORT, InetAddress.getByName("127.0.0.1")));

        msg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());
        return msg;
    }
}
