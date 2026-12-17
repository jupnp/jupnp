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
package org.jupnp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

class SearchResponseSchedulerTest {

    @Test
    void defaultConfigurationShutsDownItsScheduler() throws Exception {
        DefaultUpnpServiceConfiguration configuration = new DefaultUpnpServiceConfiguration();
        ScheduledExecutorService scheduler = configuration.getSearchResponseScheduler();
        try {
            assertSchedulerOfConfiguration(scheduler);
        } finally {
            configuration.shutdown();
        }
        assertTrue(scheduler.isShutdown());
    }

    @Test
    void osgiConfigurationCreatesNewSchedulerAfterShutdown() throws Exception {
        OSGiUpnpServiceConfiguration configuration = new OSGiUpnpServiceConfiguration();
        configuration.createExecutorServices();
        ScheduledExecutorService scheduler = configuration.getSearchResponseScheduler();
        try {
            assertSchedulerOfConfiguration(scheduler);

            // The configuration is ready to be used again after a shutdown
            configuration.shutdown();
            assertTrue(scheduler.isShutdown());
            assertNotSame(scheduler, configuration.getSearchResponseScheduler());
            assertFalse(configuration.getSearchResponseScheduler().isShutdown());
        } finally {
            configuration.shutdownExecutorServices();
        }
        assertTrue(configuration.getSearchResponseScheduler().isShutdown());
    }

    private static void assertSchedulerOfConfiguration(ScheduledExecutorService scheduler) throws Exception {
        ScheduledThreadPoolExecutor executor = assertInstanceOf(ScheduledThreadPoolExecutor.class, scheduler);
        assertTrue(executor.getRemoveOnCancelPolicy());
        Thread thread = scheduler.schedule(Thread::currentThread, 0, TimeUnit.MILLISECONDS).get(30, TimeUnit.SECONDS);
        assertTrue(thread.isDaemon(), "The scheduler thread must not keep the JVM running");
    }
}
