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

import org.junit.jupiter.api.Test;
import org.jupnp.UpnpService;
import org.jupnp.data.SampleData;
import org.jupnp.data.SampleDeviceRoot;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.Constants;
import org.jupnp.model.message.IncomingDatagramMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.discovery.IncomingSearchResponse;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.message.header.EXTHeader;
import org.jupnp.model.message.header.HostHeader;
import org.jupnp.model.message.header.LocationHeader;
import org.jupnp.model.message.header.MaxAgeHeader;
import org.jupnp.model.message.header.STAllHeader;
import org.jupnp.model.message.header.UDNHeader;
import org.jupnp.model.message.header.USNRootDeviceHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.profile.RemoteClientInfo;
import org.jupnp.model.types.UDN;
import org.jupnp.protocol.RetrieveRemoteDescriptors;

/**
 * @author Christian Bauer
 */
class SearchResponseTest {

    @Test
    void receivedValidResponse() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        RemoteDevice rd = SampleData.createRemoteDevice();

        IncomingSearchResponse msg = createResponseMessage(new STAllHeader());
        msg.getHeaders().add(UpnpHeader.Type.USN, new USNRootDeviceHeader(rd.getIdentity().getUdn()));
        msg.getHeaders().add(UpnpHeader.Type.LOCATION, new LocationHeader(SampleDeviceRoot.getDeviceDescriptorURL()));
        msg.getHeaders().add(UpnpHeader.Type.MAX_AGE, new MaxAgeHeader(rd.getIdentity().getMaxAgeSeconds()));

        upnpService.getProtocolFactory().createReceivingAsync(msg).run();
        Thread.sleep(100);
        assertEquals(1, upnpService.getRouter().getSentStreamRequestMessages().size());
    }

    @Test
    void receivedInvalidSearchResponses() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        RemoteDevice rd = SampleData.createRemoteDevice();

        // Missing USN header
        IncomingSearchResponse msg = createResponseMessage(new STAllHeader());
        upnpService.getProtocolFactory().createReceivingAsync(msg).run();
        Thread.sleep(100);
        assertEquals(0, upnpService.getRouter().getSentStreamRequestMessages().size());

        // Missing location header
        msg = createResponseMessage(new STAllHeader());
        msg.getHeaders().add(UpnpHeader.Type.USN, new USNRootDeviceHeader(rd.getIdentity().getUdn()));
        upnpService.getProtocolFactory().createReceivingAsync(msg).run();
        Thread.sleep(100);
        assertEquals(0, upnpService.getRouter().getSentStreamRequestMessages().size());

        // Missing max age header
        msg = createResponseMessage(new STAllHeader());
        msg.getHeaders().add(UpnpHeader.Type.USN, new USNRootDeviceHeader(rd.getIdentity().getUdn()));
        msg.getHeaders().add(UpnpHeader.Type.LOCATION, new LocationHeader(SampleDeviceRoot.getDeviceDescriptorURL()));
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

        IncomingSearchResponse msg = createResponseMessage(new STAllHeader());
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

        RemoteDevice rd = SampleData.createRemoteDevice();
        RemoteDevice embedded = rd.getEmbeddedDevices()[0];

        upnpService.getRegistry().addDevice(rd);

        assertEquals(1, upnpService.getRegistry().getRemoteDevices().size());

        IncomingSearchResponse msg = createResponseMessage(new STAllHeader());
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
    void receivedResponseAfterFailedServiceDescription() throws Exception {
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
                            StreamResponseMessage[] messages = new StreamResponseMessage[6];
                            messages[0] = deviceDescriptor;
                            messages[4] = deviceDescriptor;
                            // The first service fails initially. The others work and need no second request.
                            int[] responseIndexes = { 5, 2, 3 };
                            for (int i = 0; i < responseIndexes.length; i++) {
                                messages[responseIndexes[i]] = new StreamResponseMessage(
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

        RemoteDevice rd = new RemoteDevice(SampleData.createRemoteDeviceIdentity());
        UDN udn = rd.getIdentity().getUdn();

        // The device is added to the registry although its services could not be described
        new RetrieveRemoteDescriptors(upnpService, rd).run();
        assertEquals(4, upnpService.getRouter().getSentStreamRequestMessages().size());
        assertEquals(1, upnpService.getRegistry().getRemoteDevices().size());
        RemoteDevice partial = upnpService.getRegistry().getRemoteDevice(udn, true);
        assertEquals(2, partial.findServices().length);
        assertEquals(2, partial.getDescriptorRetry().describedServices);

        IncomingSearchResponse msg = createResponseMessage(new STAllHeader());
        msg.getHeaders().add(UpnpHeader.Type.USN, new USNRootDeviceHeader(udn));
        msg.getHeaders().add(UpnpHeader.Type.LOCATION, new LocationHeader(SampleDeviceRoot.getDeviceDescriptorURL()));
        msg.getHeaders().add(UpnpHeader.Type.MAX_AGE, new MaxAgeHeader(rd.getIdentity().getMaxAgeSeconds()));

        upnpService.getProtocolFactory().createReceivingAsync(msg).run();
        assertEquals(4, upnpService.getRouter().getSentStreamRequestMessages().size());

        // It is replaced once the missing service responds.
        partial.setDescriptorRetry(new RemoteDevice.DescriptorRetry(System.nanoTime(), 0, 2));
        upnpService.getProtocolFactory().createReceivingAsync(msg).run();
        assertEquals(6, upnpService.getRouter().getSentStreamRequestMessages().size());
        assertEquals(1, upnpService.getRegistry().getRemoteDevices().size());
        assertEquals(3, upnpService.getRegistry().getRemoteDevice(udn, true).findServices().length);
        assertNull(upnpService.getRegistry().getRemoteDevice(udn, true).getDescriptorRetry());

        // From now on it is a known device
        upnpService.getProtocolFactory().createReceivingAsync(msg).run();
        assertEquals(6, upnpService.getRouter().getSentStreamRequestMessages().size());
    }

    protected IncomingSearchResponse createResponseMessage(UpnpHeader stHeader) throws UnknownHostException {
        IncomingSearchResponse msg = new IncomingSearchResponse(new IncomingDatagramMessage<>(
                new UpnpResponse(UpnpResponse.Status.OK), InetAddress.getByName("127.0.0.1"),
                Constants.UPNP_MULTICAST_PORT, InetAddress.getByName("127.0.0.1")));

        msg.getHeaders().add(UpnpHeader.Type.ST, stHeader);
        msg.getHeaders().add(UpnpHeader.Type.EXT, new EXTHeader());
        msg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());
        return msg;
    }
}
