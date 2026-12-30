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

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;

/**
 * The maintainer queues operations while it holds the lock of the remote items, and it can still be doing that when
 * the registry is shut down. The operations which are then executed by the shutdown, renewals of outgoing
 * subscriptions, need that lock as well.
 */
class RegistryShutdownTest {

    @Test
    void pendingOperationsOnShutdownDoNotDeadlockWithRunningMaintenance() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        RegistryImpl registry = (RegistryImpl) upnpService.getRegistry();

        CountDownLatch maintenanceHasLock = new CountDownLatch(1);
        CountDownLatch operationRuns = new CountDownLatch(1);
        AtomicBoolean operationCompleted = new AtomicBoolean();

        // Like SendingRenewal: needs the lock of the remote items when it has its response
        registry.executeAsyncProtocol(() -> {
            operationRuns.countDown();
            registry.getRemoteDevices();
            operationCompleted.set(true);
        });

        // Like RegistryImpl#maintain(): queues the next operation while holding the lock of the remote items
        Thread maintenance = new Thread(() -> {
            registry.remoteItemsLock.writeLock().lock();
            try {
                maintenanceHasLock.countDown();
                if (operationRuns.await(10, TimeUnit.SECONDS)) {
                    registry.executeAsyncProtocol(() -> {
                    });
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                registry.remoteItemsLock.writeLock().unlock();
            }
        });
        maintenance.setDaemon(true);
        maintenance.start();
        assertTrue(maintenanceHasLock.await(10, TimeUnit.SECONDS));

        assertTimeoutPreemptively(Duration.ofSeconds(10), registry::shutdown);
        assertTrue(operationCompleted.get());
    }

    @ParameterizedTest
    @CsvSource({ "0, 15", "10, 15", "30, 35" })
    void unsubscribeTimeoutIsLongerThanRequestTimeout(int requestTimeout, int unsubscribeTimeout) {
        MockUpnpService upnpService = new MockUpnpService() {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public int getStreamRequestTimeoutSeconds() {
                        return requestTimeout;
                    }
                };
            }
        };
        upnpService.startup();
        try {
            assertEquals(unsubscribeTimeout, ((RegistryImpl) upnpService.getRegistry()).getUnsubscribeTimeoutSeconds());
        } finally {
            upnpService.shutdown();
        }
    }
}
