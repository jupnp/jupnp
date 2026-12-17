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
package org.jupnp.service;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.jupnp.OSGiUpnpServiceConfiguration;

class OSGiTransportExecutorTest {

    @Test
    void lifecycleTasksCanRunWhileTheMainExecutorIsBusyAndRestartAfterShutdown() throws Exception {
        TestConfiguration configuration = new TestConfiguration();
        CountDownLatch busy = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch transportTasks = new CountDownLatch(2);
        ExecutorService lifecycle = configuration.getMulticastReceiverExecutor();
        try {
            configuration.getSyncProtocolExecutorService().execute(() -> {
                busy.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(busy.await(5, TimeUnit.SECONDS));
            assertSame(lifecycle, configuration.getDatagramIOExecutor());
            assertSame(lifecycle, configuration.getStreamServerExecutorService());
            configuration.getStreamServerExecutorService().execute(transportTasks::countDown);
            configuration.getRegistryMaintainerExecutor().execute(transportTasks::countDown);
            assertTrue(transportTasks.await(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            configuration.shutdown();
        }

        assertTrue(lifecycle.isShutdown());
        assertNotSame(lifecycle, configuration.getMulticastReceiverExecutor());
    }

    private static class TestConfiguration extends OSGiUpnpServiceConfiguration {

        TestConfiguration() {
            activate(Map.of("threadPoolSize", "1"));
        }
    }
}
