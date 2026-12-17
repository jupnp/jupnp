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

import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.data.SampleServiceTwo;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.types.UDN;
import org.jupnp.util.URIUtil;

/**
 * The device graphs of other descriptor hosts which claim a UDN of a root device must not keep it out of a registry
 * which holds as many remote devices, or descriptors as large, as it may: they make room for it.
 */
class EmbeddedUdnClaimLimitTest {

    private Integer maxCount;
    private Long maxSize;

    @Test
    void rootDeviceReplacesForeignClaimWhenTheRegistryHoldsAsManyDevicesAsItMay() throws Exception {
        maxCount = 1;
        Registry registry = createRegistry();
        registry.addDevice(SampleData.createRemoteDevice(), 1000);

        registry.addDevice(EmbeddedUdnClaimTest.createOwner(new SampleServiceTwo()), 1000);

        assertNotNull(registry.getRemoteDevice(EmbeddedUdnClaimTest.CLAIMED_UDN, true));
        assertEquals(1, registry.getRemoteDevices().size());
    }

    @Test
    void rootDeviceReplacesForeignClaimWhenTheDescriptorsFillTheRegistry() throws Exception {
        maxSize = 1500L;
        Registry registry = createRegistry();
        registry.addDevice(SampleData.createRemoteDevice(), 1000);

        registry.addDevice(EmbeddedUdnClaimTest.createOwner(new SampleServiceTwo()), 1000);

        assertNotNull(registry.getRemoteDevice(EmbeddedUdnClaimTest.CLAIMED_UDN, true));
        assertEquals(1, registry.getRemoteDevices().size());
    }

    @Test
    void deviceWhichReplacesNothingIsRefusedByFullRegistry() throws Exception {
        maxCount = 1;
        Registry registry = createRegistry();
        registry.addDevice(EmbeddedUdnClaimTest.createRemoteDevice(new UDN("other-root"),
                URIUtil.createAbsoluteURL(SampleData.getLocalBaseURL(), URI.create("/other/desc")),
                SampleData.getLocalBaseAddress(), new UDN("other-embedded")), 1000);

        RemoteDevice owner = EmbeddedUdnClaimTest.createOwner(new SampleServiceTwo());
        assertThrows(RegistrationException.class, () -> registry.addDevice(owner, 1000));

        assertNull(registry.getRemoteDevice(EmbeddedUdnClaimTest.CLAIMED_UDN, true));
        assertEquals(1, registry.getRemoteDevices().size());
    }

    private Registry createRegistry() {
        MockUpnpService upnpService = new MockUpnpService(new MockUpnpServiceConfiguration() {
            @Override
            public int getRemoteDeviceMaxCount() {
                return maxCount != null ? maxCount : super.getRemoteDeviceMaxCount();
            }

            @Override
            public long getRemoteDescriptorsMaxSize() {
                return maxSize != null ? maxSize : super.getRemoteDescriptorsMaxSize();
            }
        });
        upnpService.startup();
        return upnpService.getRegistry();
    }
}
