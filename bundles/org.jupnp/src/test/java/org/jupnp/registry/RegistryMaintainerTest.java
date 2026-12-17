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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/**
 * Tests for {@link RegistryMaintainer}.
 */
class RegistryMaintainerTest {

    /**
     * Nothing restarts the maintenance loop, so a failed run (here an Error, as thrown by any allocation while the
     * heap is exhausted for a moment) must not be the last one.
     */
    @Test
    void maintenanceLoopSurvivesErrorInMaintenanceRun() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch secondRun = new CountDownLatch(1);
        RegistryImpl registry = new RegistryImpl() {
            @Override
            void maintain() {
                if (runs.incrementAndGet() == 1) {
                    throw new OutOfMemoryError("Java heap space (simulated)");
                }
                secondRun.countDown();
            }
        };

        RegistryMaintainer maintainer = new RegistryMaintainer(registry, 10);
        Thread loop = new Thread(maintainer, "registry-maintainer-test");
        loop.setUncaughtExceptionHandler((thread, throwable) -> {
            // the assertion below reports the failure
        });
        loop.start();

        try {
            assertTrue(secondRun.await(5, TimeUnit.SECONDS), "no maintenance run after the failed one");
        } finally {
            maintainer.stop();
            loop.join(5000);
        }
    }
}
