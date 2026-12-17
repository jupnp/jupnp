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
package org.jupnp.local;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.types.UDN;

/**
 * A remote device discovered on the network must not be able to prevent the registration of a local device with
 * the same UDN, the local device always wins (as it does in the opposite order, see RemoteItems#update()).
 */
class LocalDeviceUdnClaimedByRemoteTest {

    @Test
    void localDeviceIsAddedWhenRemoteDeviceClaimsItsUdn() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        RemoteDevice remoteDevice = SampleData.createRemoteDevice();
        LocalDevice localDevice = SampleData.createLocalDevice();
        UDN udn = localDevice.getIdentity().getUdn();
        assertEquals(udn, remoteDevice.getIdentity().getUdn());

        upnpService.getRegistry().addDevice(remoteDevice);
        assertSame(remoteDevice, upnpService.getRegistry().getRemoteDevice(udn, true));

        upnpService.getRegistry().addDevice(localDevice);

        assertSame(localDevice, upnpService.getRegistry().getLocalDevice(udn, true));
        assertSame(localDevice, upnpService.getRegistry().getDevice(udn, true));
        assertNull(upnpService.getRegistry().getRemoteDevice(udn, true));
        assertEquals(0, upnpService.getRegistry().getRemoteDevices().size());

        // The remote device stays ignored while the local device is registered
        assertTrue(upnpService.getRegistry().update(remoteDevice.getIdentity()));
        assertNull(upnpService.getRegistry().getRemoteDevice(udn, true));

        // Adding the same local device again is still a no-op
        upnpService.getRegistry().addDevice(localDevice);
        assertEquals(1, upnpService.getRegistry().getLocalDevices().size());

        upnpService.shutdown();
    }
}
