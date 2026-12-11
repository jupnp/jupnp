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
package org.jupnp.registry;

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.data.SampleDeviceEmbeddedOne;
import org.jupnp.data.SampleDeviceEmbeddedTwo;
import org.jupnp.data.SampleDeviceRoot;
import org.jupnp.data.SampleService;
import org.jupnp.data.SampleServiceOne;
import org.jupnp.data.SampleServiceThree;
import org.jupnp.data.SampleServiceTwo;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.Constants;
import org.jupnp.model.Namespace;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.RemoteGENASubscription;
import org.jupnp.model.message.IncomingDatagramMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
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
import org.jupnp.model.meta.Device;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.profile.RemoteClientInfo;
import org.jupnp.model.resource.Resource;
import org.jupnp.model.resource.ServiceEventCallbackResource;
import org.jupnp.model.types.NotificationSubtype;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDN;
import org.jupnp.util.URIUtil;

/**
 * The UDN of a device is public, and any device on the network can describe an embedded device with that UDN. Such a
 * claim must not keep the root device with that UDN from being discovered: a root device outranks the device graphs
 * of other descriptor hosts which merely embed a device with its UDN. Nor must such a claim keep a composite device
 * which embeds a device with that UDN out of the registry.
 */
class EmbeddedUdnClaimTest {

    static final UDN CLAIMED_UDN = SampleDeviceEmbeddedOne.getEmbeddedOneUDN();
    static final String SUBSCRIPTION_ID = "uuid:1234";

    @Test
    void rootDeviceIsDiscoveredDespiteForeignEmbeddedClaim() throws Exception {
        // The genuine root device on 127.0.0.2, its UDN and service are those of the embedded device claimed below
        final RemoteDevice owner = createOwner(new SampleServiceTwo());

        MockUpnpService upnpService = new MockUpnpService() {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public StreamResponseMessage[] getStreamResponseMessages() {
                        try {
                            String deviceDescriptorXML = getConfiguration().getDeviceDescriptorBinderUDA10()
                                    .generate(owner, new RemoteClientInfo(), getConfiguration().getNamespace());
                            String serviceXML = getConfiguration().getServiceDescriptorBinderUDA10()
                                    .generate(owner.findServices()[0]);
                            return new StreamResponseMessage[] {
                                    new StreamResponseMessage(deviceDescriptorXML,
                                            ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8),
                                    new StreamResponseMessage(serviceXML,
                                            ContentTypeHeader.DEFAULT_CONTENT_TYPE_UTF8) };
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    }
                };
            }
        };
        upnpService.startup();
        Registry registry = upnpService.getRegistry();

        // A device graph from 127.0.0.1 which embeds a device with the UDN of the genuine root device
        RemoteDevice foreignGraph = SampleData.createRemoteDevice();
        registry.addDevice(foreignGraph);
        RemoteService claimedService = foreignGraph.findDevice(CLAIMED_UDN).getServices()[0];
        final List<CancelReason> ended = new ArrayList<>();
        RemoteGENASubscription subscription = createSubscription(claimedService, ended);
        registry.addRemoteSubscription(subscription);

        RecordingListener listener = new RecordingListener();
        registry.addListener(listener);

        // The genuine root device announces itself
        IncomingNotificationRequest msg = createAliveMessage(SampleData.getSecondLocalBaseAddress());
        msg.getHeaders().add(UpnpHeader.Type.NT, new RootDeviceHeader());
        msg.getHeaders().add(UpnpHeader.Type.USN, new USNRootDeviceHeader(CLAIMED_UDN));
        msg.getHeaders().add(UpnpHeader.Type.LOCATION, new LocationHeader(owner.getIdentity().getDescriptorURL()));
        upnpService.getProtocolFactory().createReceivingAsync(msg).run();

        // Its descriptors have been retrieved and it is registered
        assertEquals(2, upnpService.getRouter().getSentStreamRequestMessages().size());
        RemoteDevice registered = registry.getRemoteDevice(CLAIMED_UDN, true);
        assertNotNull(registered);
        assertTrue(registered.isRoot());
        assertEquals("127.0.0.2", registered.getIdentity().getDescriptorURL().getHost());
        assertSame(registered, registry.getRemoteDevice(CLAIMED_UDN, false));
        assertEquals(Collections.singletonList(registered), listener.added);

        // The graph which merely embedded the UDN is gone, with its devices, resources and subscriptions
        assertEquals(Collections.singletonList(foreignGraph), listener.removed);
        assertEquals(1, registry.getRemoteDevices().size());
        assertNull(registry.getRemoteDevice(foreignGraph.getIdentity().getUdn(), false));
        assertNull(registry.getRemoteDevice(
                foreignGraph.findDevice(CLAIMED_UDN).getEmbeddedDevices()[0].getIdentity().getUdn(), false));
        assertNull(registry.getRemoteSubscription(SUBSCRIPTION_ID));
        assertEquals(Collections.singletonList(CancelReason.DEVICE_WAS_REMOVED), ended);
        assertEquals(1, registry.getResources().size());
        ServiceEventCallbackResource resource = registry.getResource(ServiceEventCallbackResource.class,
                upnpService.getConfiguration().getNamespace().getEventCallbackPath(claimedService));
        assertSame(registered.getServices()[0], resource.getModel());

        // From now on its announcements are refreshes
        upnpService.getProtocolFactory().createReceivingAsync(msg).run();
        assertEquals(2, upnpService.getRouter().getSentStreamRequestMessages().size());
        assertEquals(Collections.singletonList(registered), listener.updated);

        upnpService.shutdown();
    }

    @Test
    void foreignEmbeddedClaimIsOnlyRemovedOnceRootDeviceIsValidated() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();

        RemoteDevice foreignGraph = SampleData.createRemoteDevice();
        registry.addDevice(foreignGraph);
        final List<CancelReason> ended = new ArrayList<>();
        RemoteGENASubscription subscription = createSubscription(foreignGraph.findDevice(CLAIMED_UDN).getServices()[0],
                ended);
        registry.addRemoteSubscription(subscription);
        int resources = registry.getResources().size();

        // The root device has a resource which conflicts with a resource that does not belong to the foreign graph
        RemoteDevice owner = createOwner(new SampleServiceOne());
        URI conflictingPath = upnpService.getConfiguration().getNamespace()
                .getEventCallbackPath(owner.getServices()[0]);
        assertNull(registry.getResource(conflictingPath));
        registry.addResource(new Resource<>(conflictingPath, "foo"));

        RecordingListener listener = new RecordingListener();
        registry.addListener(listener);

        assertFalse(registry.update(owner.getIdentity()));
        assertThrows(RegistrationException.class, () -> registry.addDevice(owner));

        assertTrue(listener.added.isEmpty());
        assertTrue(listener.removed.isEmpty());
        assertNull(registry.getRemoteDevice(CLAIMED_UDN, true));
        assertSame(foreignGraph, registry.getRemoteDevice(foreignGraph.getIdentity().getUdn(), true));
        assertSame(foreignGraph.findDevice(CLAIMED_UDN), registry.getRemoteDevice(CLAIMED_UDN, false));
        assertSame(subscription, registry.getRemoteSubscription(SUBSCRIPTION_ID));
        assertTrue(ended.isEmpty());
        assertEquals(resources + 1, registry.getResources().size());

        upnpService.shutdown();
    }

    @Test
    void embeddedDeviceKeepsItsOwnerAgainstForeignEmbeddedClaim() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();

        RemoteDevice first = createRemoteDevice(new UDN("MY-DEVICE-FIRST"), SampleDeviceRoot.getDeviceDescriptorURL(),
                SampleData.getLocalBaseAddress(), CLAIMED_UDN);
        RemoteDevice second = createRemoteDevice(new UDN("MY-DEVICE-SECOND"),
                SampleDeviceRoot.getSecondDeviceDescriptorURL(), SampleData.getSecondLocalBaseAddress(), CLAIMED_UDN);
        RemoteDeviceIdentity embeddedInFirst = first.getEmbeddedDevices()[0].getIdentity();
        RemoteDeviceIdentity embeddedInSecond = second.getEmbeddedDevices()[0].getIdentity();

        registry.addDevice(first);
        RecordingListener listener = new RecordingListener();
        registry.addListener(listener);

        // The embedded device is announced from another host: not known, but the owner is not touched either
        assertFalse(registry.update(embeddedInSecond));
        assertTrue(listener.updated.isEmpty());

        // The descriptor of the other host also only embeds the UDN, the first graph stays its owner
        registry.addDevice(second);
        assertEquals(Collections.singletonList(second), listener.added);
        assertTrue(listener.removed.isEmpty());
        assertEquals(2, registry.getRemoteDevices().size());
        assertSame(first, registry.getRemoteDevice(first.getIdentity().getUdn(), true));
        assertSame(second, registry.getRemoteDevice(second.getIdentity().getUdn(), true));
        assertNull(registry.getRemoteDevice(CLAIMED_UDN, true));
        assertSame(first.getEmbeddedDevices()[0], registry.getRemoteDevice(CLAIMED_UDN, false));

        // An announcement of the embedded device refreshes the graph of the announcing host only
        assertTrue(registry.update(embeddedInSecond));
        assertEquals(Collections.singletonList(second), listener.updated);
        assertTrue(registry.update(embeddedInFirst));
        assertEquals(Arrays.asList(second, first), listener.updated);
        assertTrue(listener.removed.isEmpty());
        assertEquals(2, registry.getRemoteDevices().size());
        assertSame(first.getEmbeddedDevices()[0], registry.getRemoteDevice(CLAIMED_UDN, false));

        upnpService.shutdown();
    }

    @Test
    void compositeDeviceOutranksForeignClaimOfItsEmbeddedDevice() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();

        // A device graph from 127.0.0.2 which embeds a device with the UDN and service of an embedded device of the
        // genuine composite device, e.g. after a forged byebye removed the genuine device
        RemoteDevice foreignGraph = createRemoteDevice(new UDN("MY-DEVICE-FOREIGN"),
                SampleDeviceRoot.getSecondDeviceDescriptorURL(), SampleData.getSecondLocalBaseAddress(), CLAIMED_UDN,
                new SampleServiceTwo());
        registry.addDevice(foreignGraph);
        RemoteService claimedService = foreignGraph.findDevice(CLAIMED_UDN).getServices()[0];
        final List<CancelReason> ended = new ArrayList<>();
        registry.addRemoteSubscription(createSubscription(claimedService, ended));

        RecordingListener listener = new RecordingListener();
        registry.addListener(listener);

        // The genuine composite device on 127.0.0.1 is registered and replaces the foreign graph
        RemoteDevice compositeDevice = SampleData.createRemoteDevice();
        registry.addDevice(compositeDevice);

        assertEquals(Collections.singletonList(compositeDevice), listener.added);
        assertEquals(Collections.singletonList(foreignGraph), listener.removed);
        assertEquals(1, registry.getRemoteDevices().size());
        assertSame(compositeDevice, registry.getRemoteDevice(compositeDevice.getIdentity().getUdn(), true));
        assertSame(compositeDevice.findDevice(CLAIMED_UDN), registry.getRemoteDevice(CLAIMED_UDN, false));
        assertNull(registry.getRemoteDevice(foreignGraph.getIdentity().getUdn(), false));
        assertNull(registry.getRemoteSubscription(SUBSCRIPTION_ID));
        assertEquals(Collections.singletonList(CancelReason.DEVICE_WAS_REMOVED), ended);
        assertEquals(3, registry.getResources().size());
        ServiceEventCallbackResource resource = registry.getResource(ServiceEventCallbackResource.class,
                upnpService.getConfiguration().getNamespace().getEventCallbackPath(claimedService));
        assertSame(compositeDevice.findDevice(CLAIMED_UDN).getServices()[0], resource.getModel());

        upnpService.shutdown();
    }

    @Test
    void foreignClaimOfEmbeddedDeviceIsOnlyRemovedOnceCompositeDeviceIsValidated() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();

        RemoteDevice foreignGraph = createRemoteDevice(new UDN("MY-DEVICE-FOREIGN"),
                SampleDeviceRoot.getSecondDeviceDescriptorURL(), SampleData.getSecondLocalBaseAddress(),
                SampleDeviceEmbeddedTwo.getEmbeddedTwoUDN(), new SampleServiceThree());
        registry.addDevice(foreignGraph);
        final List<CancelReason> ended = new ArrayList<>();
        RemoteGENASubscription subscription = createSubscription(foreignGraph.getEmbeddedDevices()[0].getServices()[0],
                ended);
        registry.addRemoteSubscription(subscription);

        // Another resource of the composite device conflicts with a resource that does not belong to the foreign graph
        RemoteDevice compositeDevice = SampleData.createRemoteDevice();
        URI conflictingPath = upnpService.getConfiguration().getNamespace()
                .getEventCallbackPath(compositeDevice.findDevice(CLAIMED_UDN).getServices()[0]);
        registry.addResource(new Resource<>(conflictingPath, "foo"));

        RecordingListener listener = new RecordingListener();
        registry.addListener(listener);

        assertThrows(RegistrationException.class, () -> registry.addDevice(compositeDevice));

        assertTrue(listener.added.isEmpty());
        assertTrue(listener.removed.isEmpty());
        assertNull(registry.getRemoteDevice(compositeDevice.getIdentity().getUdn(), true));
        assertSame(foreignGraph, registry.getRemoteDevice(foreignGraph.getIdentity().getUdn(), true));
        assertSame(foreignGraph.getEmbeddedDevices()[0],
                registry.getRemoteDevice(SampleDeviceEmbeddedTwo.getEmbeddedTwoUDN(), false));
        assertSame(subscription, registry.getRemoteSubscription(SUBSCRIPTION_ID));
        assertTrue(ended.isEmpty());
        assertEquals(2, registry.getResources().size());

        upnpService.shutdown();
    }

    @Test
    void claimOfEmbeddedDeviceFromSameDescriptorHostStaysConflict() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();

        RemoteDevice otherGraph = createRemoteDevice(new UDN("MY-DEVICE-OTHER"),
                SampleDeviceRoot.getDeviceDescriptorURL(), SampleData.getLocalBaseAddress(), CLAIMED_UDN,
                new SampleServiceTwo());
        registry.addDevice(otherGraph);
        RecordingListener listener = new RecordingListener();
        registry.addListener(listener);

        RemoteDevice compositeDevice = SampleData.createRemoteDevice();
        assertThrows(RegistrationException.class, () -> registry.addDevice(compositeDevice));

        assertTrue(listener.removed.isEmpty());
        assertNull(registry.getRemoteDevice(compositeDevice.getIdentity().getUdn(), true));
        assertSame(otherGraph, registry.getRemoteDevice(otherGraph.getIdentity().getUdn(), true));
        assertSame(otherGraph.getEmbeddedDevices()[0], registry.getRemoteDevice(CLAIMED_UDN, false));

        upnpService.shutdown();
    }

    @Test
    void graphWhichClaimsNoUdnOfCompositeDeviceStaysConflict() throws Exception {
        // The paths of this namespace do not contain the UDN, the resources of unrelated devices can conflict
        MockUpnpService upnpService = new MockUpnpService(new MockUpnpServiceConfiguration(false, false) {
            @Override
            protected Namespace createNamespace() {
                return new Namespace() {
                    @Override
                    protected String getDevicePath(Device device) {
                        return DEVICE + "/any";
                    }
                };
            }
        });
        upnpService.startup();
        Registry registry = upnpService.getRegistry();

        RemoteDevice foreignGraph = createRemoteDevice(new UDN("MY-DEVICE-FOREIGN"),
                SampleDeviceRoot.getSecondDeviceDescriptorURL(), SampleData.getSecondLocalBaseAddress(),
                new UDN("MY-DEVICE-OTHER"), new SampleServiceTwo());
        registry.addDevice(foreignGraph);
        RecordingListener listener = new RecordingListener();
        registry.addListener(listener);

        RemoteDevice compositeDevice = SampleData.createRemoteDevice();
        assertThrows(RegistrationException.class, () -> registry.addDevice(compositeDevice));

        assertTrue(listener.removed.isEmpty());
        assertNull(registry.getRemoteDevice(compositeDevice.getIdentity().getUdn(), true));
        assertSame(foreignGraph, registry.getRemoteDevice(foreignGraph.getIdentity().getUdn(), true));

        upnpService.shutdown();
    }

    @Test
    void aliveOfEmbeddedDeviceFromItsOwnHostIsRefresh() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();

        RemoteDevice rd = SampleData.createRemoteDevice();
        registry.addDevice(rd);
        RecordingListener listener = new RecordingListener();
        registry.addListener(listener);

        IncomingNotificationRequest msg = createAliveMessage(SampleData.getLocalBaseAddress());
        msg.getHeaders().add(UpnpHeader.Type.NT, new UDNHeader(CLAIMED_UDN));
        msg.getHeaders().add(UpnpHeader.Type.USN, new UDNHeader(CLAIMED_UDN));
        msg.getHeaders().add(UpnpHeader.Type.LOCATION, new LocationHeader(SampleDeviceRoot.getDeviceDescriptorURL()));
        upnpService.getProtocolFactory().createReceivingAsync(msg).run();

        assertEquals(0, upnpService.getRouter().getSentStreamRequestMessages().size());
        assertEquals(Collections.singletonList(rd), listener.updated);
        assertTrue(listener.added.isEmpty());
        assertTrue(listener.removed.isEmpty());
        assertEquals(1, registry.getRemoteDevices().size());
        assertSame(rd, registry.getRemoteDevice(rd.getIdentity().getUdn(), true));
        assertSame(rd.findDevice(CLAIMED_UDN), registry.getRemoteDevice(CLAIMED_UDN, false));

        upnpService.shutdown();
    }

    static RemoteDevice createOwner(SampleService service) {
        RemoteDeviceIdentity identity = new RemoteDeviceIdentity(CLAIMED_UDN, 1800,
                URIUtil.createAbsoluteURL(SampleData.getSecondLocalBaseURL(), URI.create("/dev/MY-DEVICE-456/desc")),
                null, SampleData.getSecondLocalBaseAddress());
        return new SampleDeviceRoot(identity, service.newInstanceRemote(SampleData.getRemoteServiceConstructor()), null)
                .newInstance(SampleData.getRemoteDeviceConstructor());
    }

    static RemoteDevice createRemoteDevice(UDN udn, URL descriptorURL, InetAddress address, UDN embeddedUDN)
            throws Exception {
        return createRemoteDevice(udn, descriptorURL, address, embeddedUDN, null);
    }

    static RemoteDevice createRemoteDevice(UDN udn, URL descriptorURL, InetAddress address, UDN embeddedUDN,
            SampleService embeddedService) throws Exception {
        RemoteDeviceIdentity identity = new RemoteDeviceIdentity(udn, 1800, descriptorURL, null, address);
        RemoteService service = embeddedService != null
                ? embeddedService.newInstanceRemote(SampleData.getRemoteServiceConstructor())
                : null;
        RemoteDevice embeddedDevice = new RemoteDevice(new RemoteDeviceIdentity(embeddedUDN, identity),
                new UDADeviceType("Test", 1), new DeviceDetails("Test embedded"), service);
        return new RemoteDevice(identity, new UDADeviceType("Test", 1), new DeviceDetails("Test"), (RemoteService) null,
                embeddedDevice);
    }

    static IncomingNotificationRequest createAliveMessage(InetAddress sourceAddress) throws Exception {
        IncomingNotificationRequest msg = new IncomingNotificationRequest(
                new IncomingDatagramMessage<>(new UpnpRequest(UpnpRequest.Method.NOTIFY), sourceAddress,
                        Constants.UPNP_MULTICAST_PORT, InetAddress.getByName("127.0.0.1")));
        msg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());
        msg.getHeaders().add(UpnpHeader.Type.NTS, new NTSHeader(NotificationSubtype.ALIVE));
        msg.getHeaders().add(UpnpHeader.Type.MAX_AGE, new MaxAgeHeader(1800));
        return msg;
    }

    static RemoteGENASubscription createSubscription(RemoteService service, final List<CancelReason> ended) {
        RemoteGENASubscription subscription = new RemoteGENASubscription(service, 1800) {
            @Override
            public void ended(CancelReason reason, UpnpResponse responseStatus) {
                ended.add(reason);
            }

            @Override
            public void failed(UpnpResponse responseStatus) {
            }

            @Override
            public void established() {
            }

            @Override
            public void eventReceived() {
            }

            @Override
            public void eventsMissed(int numberOfMissedEvents) {
            }

            @Override
            public void invalidMessage(UnsupportedDataException e) {
            }
        };
        subscription.setSubscriptionId(SUBSCRIPTION_ID);
        return subscription;
    }

    static class RecordingListener extends DefaultRegistryListener {
        final List<RemoteDevice> added = new ArrayList<>();
        final List<RemoteDevice> updated = new ArrayList<>();
        final List<RemoteDevice> removed = new ArrayList<>();

        @Override
        public void remoteDeviceAdded(Registry registry, RemoteDevice device) {
            added.add(device);
        }

        @Override
        public void remoteDeviceUpdated(Registry registry, RemoteDevice device) {
            updated.add(device);
        }

        @Override
        public void remoteDeviceRemoved(Registry registry, RemoteDevice device) {
            removed.add(device);
        }
    }
}
