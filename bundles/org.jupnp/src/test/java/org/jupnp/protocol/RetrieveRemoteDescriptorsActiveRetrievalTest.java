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

import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.types.UDN;

/**
 * Tests that tracking the active retrievals does not resolve the host of the descriptor URL.
 * The host is chosen by the remote device, and {@link URL#hashCode()} and {@link URL#equals(Object)}
 * resolve it with a blocking name service lookup.
 */
class RetrieveRemoteDescriptorsActiveRetrievalTest {

    @Test
    void testActiveRetrievalIsTrackedWithoutResolvingDescriptorHost() throws Exception {
        AtomicInteger lookups = new AtomicInteger();
        // Counts what URL#hashCode() and URL#equals() delegate to, instead of asking a name service
        URLStreamHandler countingHandler = new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL u) {
                throw new UnsupportedOperationException();
            }

            @Override
            protected int hashCode(URL u) {
                lookups.incrementAndGet();
                return 0;
            }

            @Override
            protected boolean equals(URL u1, URL u2) {
                lookups.incrementAndGet();
                return u1 == u2;
            }
        };
        URL descriptorURL = new URL(null, "http://device.invalid:8080/device.xml", countingHandler);
        RemoteDevice device = new RemoteDevice(
                new RemoteDeviceIdentity(new UDN("active-retrieval"), 1800, descriptorURL, null, null));

        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        try {
            assertFalse(RetrieveRemoteDescriptors.isRetrievalInProgress(device));

            AtomicBoolean inProgressWhileDescribing = new AtomicBoolean();
            new RetrieveRemoteDescriptors(upnpService, device) {
                @Override
                protected void describe() {
                    inProgressWhileDescribing.set(isRetrievalInProgress(device));
                }
            }.run();

            assertTrue(inProgressWhileDescribing.get());
            assertFalse(RetrieveRemoteDescriptors.isRetrievalInProgress(device));
            assertEquals(0, lookups.get());
        } finally {
            upnpService.shutdown();
        }
    }
}
