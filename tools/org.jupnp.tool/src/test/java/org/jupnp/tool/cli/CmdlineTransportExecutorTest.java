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
package org.jupnp.tool.cli;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

class CmdlineTransportExecutorTest {

    @Test
    void transportAndRegistryExecutorRestartsSeparatelyFromProtocolWorkers() throws Exception {
        CmdlineUPnPServiceConfiguration configuration = new CmdlineUPnPServiceConfiguration();
        ExecutorService lifecycle = configuration.getMulticastReceiverExecutor();
        try {
            assertSame(lifecycle, configuration.getDatagramIOExecutor());
            assertSame(lifecycle, configuration.getStreamServerExecutorService());
            assertSame(lifecycle, configuration.getRegistryMaintainerExecutor());
            assertNotSame(lifecycle, configuration.getSyncProtocolExecutorService());
        } finally {
            configuration.shutdown();
        }

        ExecutorService restarted = configuration.getStreamServerExecutorService();
        try {
            assertTrue(lifecycle.isShutdown());
            assertNotSame(lifecycle, restarted);
            assertTrue(restarted.submit(() -> true).get(5, TimeUnit.SECONDS));
        } finally {
            configuration.shutdown();
        }
    }
}
