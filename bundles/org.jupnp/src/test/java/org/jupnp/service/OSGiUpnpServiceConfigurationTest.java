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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.concurrent.ExecutorService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.jupnp.OSGiUpnpServiceConfiguration;

/**
 * Tests the executor on which {@link OSGiUpnpServiceConfiguration} delivers GENA events.
 */
class OSGiUpnpServiceConfigurationTest {

    final TestConfiguration configuration = new TestConfiguration();

    @AfterEach
    void deactivate() {
        configuration.deactivate();
    }

    @Test
    void eventsAreSentOnAnExecutorOfTheirOwnThatIsReplacedOnShutdown() {
        configuration.activate();
        ExecutorService eventExecutor = configuration.getEventDeliveryExecutor();
        assertNotNull(eventExecutor);
        assertNotSame(configuration.getSyncProtocolExecutorService(), eventExecutor);
        assertNotSame(configuration.getAsyncProtocolExecutor(), eventExecutor);
        assertNotSame(configuration.getStreamServerExecutorService(), eventExecutor);

        configuration.shutdown();

        assertTrue(eventExecutor.isShutdown());
        assertNotSame(eventExecutor, configuration.getEventDeliveryExecutor());
        assertFalse(configuration.getEventDeliveryExecutor().isShutdown());
    }

    static class TestConfiguration extends OSGiUpnpServiceConfiguration {

        void activate() {
            activate(Collections.emptyMap());
        }

        @Override
        protected void deactivate() {
            super.deactivate();
        }
    }
}
