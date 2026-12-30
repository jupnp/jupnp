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
package org.jupnp.transport.jetty12;

import java.util.concurrent.ExecutorService;

import org.jupnp.transport.TransportConfiguration;
import org.jupnp.transport.impl.StreamClientConfigurationImpl;
import org.jupnp.transport.spi.StreamClient;
import org.jupnp.transport.spi.StreamClientConfiguration;
import org.jupnp.transport.spi.StreamServer;
import org.osgi.service.component.annotations.Component;

/**
 * Implementation of {@link TransportConfiguration} for Jetty 12.x HTTP components.
 * <p>
 * Also registered as a {@link TransportConfiguration} OSGi service via Declarative Services, so that
 * {@link org.jupnp.OSGiUpnpServiceConfiguration}'s mandatory reference to it defers activation until this
 * bundle has actually started, rather than racing ServiceLoader-based discovery against bundle start order.
 * </p>
 * <p>
 * Each instance has its own {@link Jetty12ServerContainer}, shared by all stream servers it creates: a container
 * serves exactly one UPnP stack, so an instance must not be used for two stacks at once. The second stack would start
 * without network: its router logs an error and stays disabled.
 * {@link org.jupnp.DefaultUpnpServiceConfiguration} discovers an instance of its own.
 * </p>
 *
 * @author Holger Friedrich - initial contribution
 */
@Component(service = TransportConfiguration.class)
public class Jetty12TransportConfiguration implements TransportConfiguration {

    // Shared instance, for processes with a single UPnP stack
    public static final TransportConfiguration INSTANCE = new Jetty12TransportConfiguration();

    // One Jetty server per transport configuration (and thus per UPnP stack), not the process-wide
    // Jetty12ServerContainer.INSTANCE: a container hands the requests of all its connectors to the router of
    // one stack, so with a shared container the requests received on the addresses of a second stack would be
    // answered from the registry of the first.
    private final Jetty12ServerContainer serverContainer = new Jetty12ServerContainer();

    @Override
    public StreamClient createStreamClient(final ExecutorService executorService,
            final StreamClientConfiguration configuration) {
        StreamClientConfigurationImpl clientConfiguration = new StreamClientConfigurationImpl(executorService,
                configuration.getTimeoutSeconds(), configuration.getLogWarningSeconds(),
                configuration.getRetryAfterSeconds(), configuration.getRetryIterations());

        return new Jetty12StreamClientImpl(clientConfiguration);
    }

    @Override
    public StreamServer createStreamServer(final int listenerPort) {
        return new Jetty12StreamServerImpl(new Jetty12StreamServerConfigurationImpl(listenerPort), serverContainer);
    }
}
