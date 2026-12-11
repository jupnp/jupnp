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

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

import org.junit.jupiter.api.Test;

/**
 * Tests the executors of {@link CmdlineUPnPServiceConfiguration}.
 */
class CmdlineUPnPServiceConfigurationTest {

    @Test
    void searchResponseSchedulerIsShutDownAndCreatedAgain() {
        CmdlineUPnPServiceConfiguration configuration = new CmdlineUPnPServiceConfiguration();
        ScheduledExecutorService scheduler = configuration.getSearchResponseScheduler();
        try {
            assertNotNull(scheduler);

            // The executors are created again after a shutdown, ready for reuse
            configuration.shutdown();
            assertTrue(scheduler.isShutdown());
            assertNotSame(scheduler, configuration.getSearchResponseScheduler());
            assertFalse(configuration.getSearchResponseScheduler().isShutdown());
        } finally {
            configuration.shutdownExecutorServices();
        }
        assertTrue(configuration.getSearchResponseScheduler().isShutdown());
    }

    @Test
    void eventsAreSentOnAnExecutorOfTheirOwnThatIsReplacedOnShutdown() {
        CmdlineUPnPServiceConfiguration configuration = new CmdlineUPnPServiceConfiguration();
        ExecutorService eventExecutor = configuration.getEventDeliveryExecutor();
        assertNotSame(configuration.getSyncProtocolExecutorService(), eventExecutor);
        assertNotSame(configuration.getAsyncProtocolExecutor(), eventExecutor);

        // Like the other pools, stopped with the service and replaced for a restart
        configuration.shutdown();

        assertTrue(eventExecutor.isShutdown());
        assertNotSame(eventExecutor, configuration.getEventDeliveryExecutor());
        assertFalse(configuration.getEventDeliveryExecutor().isShutdown());
    }
}
