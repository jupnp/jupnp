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
package example.registry;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.util.Collection;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.data.SampleDeviceRoot;
import org.jupnp.data.SampleDeviceRootLocal;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.meta.Device;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.resource.DeviceDescriptorResource;
import org.jupnp.model.resource.Resource;
import org.jupnp.model.types.DeviceType;
import org.jupnp.model.types.ServiceType;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDAServiceType;
import org.jupnp.model.types.UDN;
import org.jupnp.registry.RegistrationException;
import org.jupnp.registry.Registry;

class RegistryBrowseTest {

    @Test
    void findDevice() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        LocalDevice device = SampleData.createLocalDevice();
        upnpService.getRegistry().addDevice(device);

        UDN udn = device.getIdentity().getUdn();

        Registry registry = upnpService.getRegistry();
        Device foundDevice = registry.getDevice(udn, true);

        assertEquals(udn, foundDevice.getIdentity().getUdn());

        LocalDevice localDevice = registry.getLocalDevice(udn, true);
        assertEquals(udn, localDevice.getIdentity().getUdn());

        SampleDeviceRootLocal
                .assertLocalResourcesMatch(upnpService.getConfiguration().getNamespace().getResources(device));
    }

    @Test
    void findDeviceByType() {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        LocalDevice device = SampleData.createLocalDevice();
        upnpService.getRegistry().addDevice(device);

        Registry registry = upnpService.getRegistry();

        DeviceType deviceType = new UDADeviceType("MY-DEVICE-TYPE", 1);
        Collection<Device> devices = registry.getDevices(deviceType);
        assertEquals(1, devices.size());

        ServiceType serviceType = new UDAServiceType("MY-SERVICE-TYPE-ONE", 1);
        devices = registry.getDevices(serviceType);
        assertEquals(1, devices.size());
    }

    @Test
    void findLocalDevice() {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice deviceOne = SampleData.createLocalDevice();
        upnpService.getRegistry().addDevice(deviceOne);

        DeviceDescriptorResource resource = upnpService.getRegistry().getResource(DeviceDescriptorResource.class,
                SampleDeviceRoot.getDeviceDescriptorURI());

        assertNotNull(resource);
    }

    @Test
    void findLocalDeviceInvalidRelativePath() {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice deviceOne = SampleData.createLocalDevice();
        upnpService.getRegistry().addDevice(deviceOne);

        assertThrows(IllegalArgumentException.class, () -> upnpService.getRegistry()
                .getResource(DeviceDescriptorResource.class, URI.create("http://host/invalid/absolute/URI")));
    }

    @Test
    @Disabled("TODO: For now just ignore duplicate devices because we need to test proxies")
    void registerDuplicateDevices() {
        MockUpnpService upnpService = new MockUpnpService();

        LocalDevice deviceOne = SampleData.createLocalDevice();
        upnpService.getRegistry().addDevice(deviceOne);

        LocalDevice deviceTwo = SampleData.createLocalDevice();
        assertThrows(RegistrationException.class, () -> upnpService.getRegistry().addDevice(deviceTwo));
    }

    @Test
    void findEmbeddedRemoteDevice() {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();
        RemoteDevice rd = SampleData.createRemoteDevice();
        RemoteDevice embedded = rd.getEmbeddedDevices()[0];
        RemoteDevice embeddedInEmbedded = embedded.getEmbeddedDevices()[0];

        registry.addDevice(rd);
        assertSame(rd, registry.getRemoteDevice(rd.getIdentity().getUdn(), true));
        assertSame(rd, registry.getRemoteDevice(rd.getIdentity().getUdn(), false));
        assertSame(embedded, registry.getRemoteDevice(embedded.getIdentity().getUdn(), false));
        assertSame(embeddedInEmbedded, registry.getRemoteDevice(embeddedInEmbedded.getIdentity().getUdn(), false));
        assertNull(registry.getRemoteDevice(embedded.getIdentity().getUdn(), true));
        assertSame(embedded, registry.getDevice(embedded.getIdentity().getUdn(), false));

        // An advertisement of the embedded device refreshes the root device and changes nothing else
        assertTrue(registry.update(embedded.getIdentity()));
        assertEquals(1, registry.getRemoteDevices().size());
        assertSame(rd, registry.getRemoteDevice(rd.getIdentity().getUdn(), true));
        assertSame(embedded, registry.getRemoteDevice(embedded.getIdentity().getUdn(), false));

        registry.removeDevice(rd);
        assertNull(registry.getRemoteDevice(rd.getIdentity().getUdn(), false));
        assertNull(registry.getRemoteDevice(embedded.getIdentity().getUdn(), false));
        assertNull(registry.getRemoteDevice(embeddedInEmbedded.getIdentity().getUdn(), false));
    }

    @Test
    void findRemoteDeviceWithUDNOfSeveralDevices() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();
        UDN udn = new UDN("MY-DEVICE-456");

        RemoteDevice root = createRemoteDevice(udn, null);
        RemoteDevice first = createRemoteDevice(new UDN("MY-DEVICE-FIRST"), udn);
        RemoteDevice second = createRemoteDevice(new UDN("MY-DEVICE-SECOND"), udn);
        registry.addDevice(root);
        registry.addDevice(first);
        registry.addDevice(second);
        assertEquals(3, registry.getRemoteDevices().size());

        // The root device, then the embedded device of the device graph that was registered first
        assertSame(root, registry.getRemoteDevice(udn, true));
        assertSame(root, registry.getRemoteDevice(udn, false));

        registry.removeDevice(root);
        assertNull(registry.getRemoteDevice(udn, true));
        assertSame(first.getEmbeddedDevices()[0], registry.getRemoteDevice(udn, false));

        registry.removeDevice(first);
        assertSame(second.getEmbeddedDevices()[0], registry.getRemoteDevice(udn, false));

        registry.removeDevice(second);
        assertNull(registry.getRemoteDevice(udn, false));
        assertEquals(0, registry.getRemoteDevices().size());
    }

    protected RemoteDevice createRemoteDevice(UDN udn, UDN embeddedUDN) throws Exception {
        RemoteDeviceIdentity identity = new RemoteDeviceIdentity(udn, 1800, SampleDeviceRoot.getDeviceDescriptorURL(),
                null, SampleData.getLocalBaseAddress());
        RemoteDevice embeddedDevice = embeddedUDN == null ? null
                : new RemoteDevice(new RemoteDeviceIdentity(embeddedUDN, identity), new UDADeviceType("Test", 1),
                        new DeviceDetails("Test embedded"), (RemoteService) null);
        return new RemoteDevice(identity, new UDADeviceType("Test", 1), new DeviceDetails("Test"), (RemoteService) null,
                embeddedDevice);
    }

    @Test
    void cleanupRemoteDevice() {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        RemoteDevice rd = SampleData.createRemoteDevice();

        upnpService.getRegistry().addDevice(rd);

        assertEquals(upnpService.getRegistry().getRemoteDevices().size(), 1);

        Resource resource = upnpService.getRegistry()
                .getResource(URI.create("/dev/MY-DEVICE-123/svc/upnp-org/MY-SERVICE-123/event/cb"));
        assertNotNull(resource);

        upnpService.getRegistry().removeDevice(rd);

        assertEquals(0, upnpService.getRegistry().getRemoteDevices().size());

        resource = upnpService.getRegistry()
                .getResource(URI.create("/dev/MY-DEVICE-123/svc/upnp-org/MY-SERVICE-123/event/cb"));
        assertNull(resource);
    }
}
