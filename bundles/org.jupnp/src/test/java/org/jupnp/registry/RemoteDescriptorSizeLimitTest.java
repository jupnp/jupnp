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

import java.net.URI;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.jupnp.DefaultUpnpServiceConfiguration;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.Constants;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.types.UDN;

/**
 * The descriptors of all registered remote devices must not be larger than the configured size together.
 */
class RemoteDescriptorSizeLimitTest {

    @Test
    void deviceExceedingTheLimitIsRefused() throws Exception {
        Registry registry = createRegistry(1000);
        registry.addDevice(createDevice("first", "10.0.0.1"), 600);

        RemoteDevice second = createDevice("second", "10.0.0.2");
        assertThrows(RegistrationException.class, () -> registry.addDevice(second, 401));
        assertNull(registry.getRemoteDevice(second.getIdentity().getUdn(), true));

        registry.addDevice(second, 400);
        assertEquals(2, registry.getRemoteDevices().size());
    }

    @Test
    void removedDevicesFreeTheirShare() throws Exception {
        Registry registry = createRegistry(1000);
        RemoteDevice first = createDevice("first", "10.0.0.1");
        registry.addDevice(first, 600);
        RemoteDevice second = createDevice("second", "10.0.0.2");
        assertThrows(RegistrationException.class, () -> registry.addDevice(second, 600));

        assertTrue(registry.removeDevice(first));
        registry.addDevice(second, 600);
        assertNotNull(registry.getRemoteDevice(second.getIdentity().getUdn(), true));

        registry.removeAllRemoteDevices();
        registry.addDevice(createDevice("third", "10.0.0.3"), 1000);
        assertEquals(1, registry.getRemoteDevices().size());
    }

    @Test
    void deviceWithTheSameUdnIsNotCountedTwice() throws Exception {
        Registry registry = createRegistry(1000);
        registry.addDevice(createDevice("first", "10.0.0.1"), 600);

        // Only refreshes the registered device
        registry.addDevice(createDevice("first", "10.0.0.1"), 600);
        // The device has moved to another address, it is registered again with the size of its new descriptors
        registry.addDevice(createDevice("first", "10.0.0.11"), 900);
        assertEquals(1, registry.getRemoteDevices().size());

        registry.addDevice(createDevice("second", "10.0.0.2"), 100);
        assertThrows(RegistrationException.class, () -> registry.addDevice(createDevice("third", "10.0.0.3"), 1));
    }

    @Test
    void deviceAddedWithoutSizeIsNotLimited() throws Exception {
        AtomicLong maxSize = new AtomicLong(1000);
        Registry registry = createRegistry(maxSize);
        registry.addDevice(createDevice("first", "10.0.0.1"), 1000);

        // Even when the registered devices exceed a lowered limit
        maxSize.set(500);
        assertThrows(RegistrationException.class, () -> registry.addDevice(createDevice("second", "10.0.0.2"), 1));
        registry.addDevice(createDevice("third", "10.0.0.3"));
        assertEquals(2, registry.getRemoteDevices().size());
    }

    @Test
    void defaultLimitIsDerivedFromTheHeap() {
        long expected = Math.max(4L * Constants.MAX_DESCRIPTOR_GRAPH_BYTES,
                Math.min(Runtime.getRuntime().maxMemory() / 16, 256L * 1024 * 1024));

        DefaultUpnpServiceConfiguration configuration = new DefaultUpnpServiceConfiguration();
        try {
            assertEquals(expected, configuration.getRemoteDescriptorsMaxSize());
        } finally {
            configuration.shutdown();
        }
        assertTrue(expected >= 16L * 1024 * 1024 && expected <= 256L * 1024 * 1024);
    }

    private static Registry createRegistry(long maxSize) {
        return createRegistry(new AtomicLong(maxSize));
    }

    private static Registry createRegistry(AtomicLong maxSize) {
        MockUpnpService upnpService = new MockUpnpService(new MockUpnpServiceConfiguration() {
            @Override
            public long getRemoteDescriptorsMaxSize() {
                return maxSize.get();
            }
        });
        upnpService.startup();
        return upnpService.getRegistry();
    }

    private static RemoteDevice createDevice(String udn, String host) throws Exception {
        return new RemoteDevice(new RemoteDeviceIdentity(new UDN(udn), 1800,
                URI.create("http://" + host + "/" + udn + ".xml").toURL(), null, null));
    }
}
