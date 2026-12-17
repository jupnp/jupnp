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
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/**
 * The maintenance loop is handed to an executor, which might only get to it after it has been stopped.
 */
class RegistryMaintainerStopTest {

    @Test
    void stoppedBeforeRun() {
        AtomicInteger runs = new AtomicInteger();
        RegistryMaintainer maintainer = new RegistryMaintainer(new RegistryImpl() {
            @Override
            void maintain() {
                runs.incrementAndGet();
            }
        }, 10);

        // Registry#pause() or Registry#shutdown() while the maintainer is still waiting in the executor's queue
        maintainer.stop();

        // The executor gets to it: the registry has dropped its reference, nothing could stop the loop now
        assertTimeoutPreemptively(Duration.ofSeconds(5), maintainer::run,
                "maintenance loop was started although it had been stopped");
        assertEquals(0, runs.get(), "registry was maintained although the loop had been stopped");
    }

    @Test
    void stoppedWhileRunning() {
        AtomicInteger runs = new AtomicInteger();
        RegistryMaintainer[] maintainer = new RegistryMaintainer[1];
        maintainer[0] = new RegistryMaintainer(new RegistryImpl() {
            @Override
            void maintain() {
                if (runs.incrementAndGet() == 3) {
                    maintainer[0].stop();
                }
            }
        }, 10);

        assertTimeoutPreemptively(Duration.ofSeconds(5), maintainer[0]::run,
                "maintenance loop did not end although it had been stopped");
        assertEquals(3, runs.get());
    }
}
