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

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.concurrent.ExecutorService;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests the executors of {@link OSGiUpnpServiceConfiguration} when the thread pool limits are deactivated
 * (<code>threadPoolSize</code> or <code>asyncThreadPoolSize</code> set to <code>-1</code>).
 */
class OSGiUpnpServiceConfigurationTest {

    @ParameterizedTest
    @ValueSource(strings = { "threadPoolSize", "asyncThreadPoolSize" })
    void executorsAreSharedWithoutPoolLimit(String property) {
        OSGiUpnpServiceConfiguration configuration = new OSGiUpnpServiceConfiguration();
        configuration.activate(Map.of(property, "-1"));
        try {
            assertNotNull(configuration.getRemoteListenerExecutor());
            assertSame(configuration.getRemoteListenerExecutor(), configuration.getRemoteListenerExecutor());
            assertNotNull(configuration.getSyncProtocolExecutorService());
            assertSame(configuration.getSyncProtocolExecutorService(), configuration.getSyncProtocolExecutorService());
            assertNotNull(configuration.getAsyncProtocolExecutor());
            assertSame(configuration.getAsyncProtocolExecutor(), configuration.getAsyncProtocolExecutor());
        } finally {
            configuration.shutdown();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "threadPoolSize", "asyncThreadPoolSize" })
    void executorsAreShutDownWithoutPoolLimit(String property) {
        OSGiUpnpServiceConfiguration configuration = new OSGiUpnpServiceConfiguration();
        configuration.activate(Map.of(property, "-1"));
        ExecutorService remoteExecutor = (ExecutorService) configuration.getRemoteListenerExecutor();
        ExecutorService mainExecutor = configuration.getSyncProtocolExecutorService();
        ExecutorService asyncExecutor = configuration.getAsyncProtocolExecutor();

        configuration.shutdown();

        assertTrue(remoteExecutor.isShutdown());
        assertTrue(mainExecutor.isShutdown());
        assertTrue(asyncExecutor.isShutdown());
    }
}
