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
package org.jupnp.support.igd;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.jupnp.controlpoint.ControlPoint;
import org.jupnp.model.ModelUtil;
import org.jupnp.model.action.ActionInvocation;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.meta.Device;
import org.jupnp.model.meta.Service;
import org.jupnp.model.types.DeviceType;
import org.jupnp.model.types.ServiceType;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDAServiceType;
import org.jupnp.registry.DefaultRegistryListener;
import org.jupnp.registry.Registry;
import org.jupnp.support.igd.callback.PortMappingAdd;
import org.jupnp.support.igd.callback.PortMappingDelete;
import org.jupnp.support.model.PortMapping;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Maintains UPnP port mappings on an InternetGatewayDevice automatically.
 * <p>
 * This listener will wait for discovered devices which support either
 * {@code WANIPConnection} or the {@code WANPPPConnection} service. As soon as any such
 * service is discovered, the desired port mapping will be created. When the UPnP service
 * is shutting down, all previously established port mappings with all services will
 * be deleted.
 * </p>
 * <p>
 * The listener limits how many services it configures and gives each of them its own cleanup task on shutdown.
 * Override {@link #getShutdownTimeout()} when the configured HTTP request timeout differs from the default.
 * </p>
 * <p>
 * The listener keeps its state for each registry separately. After a UPnP service was shut down and started again,
 * the listener can be added to the new registry and maps the ports on the gateways which that one discovers.
 * </p>
 * <p>
 * The following listener maps external WAN TCP port 8123 to internal host 10.0.0.2:
 * </p>
 * 
 * <pre>{@code
 * upnpService.getRegistry()
 *         .addListener(newPortMappingListener(newPortMapping(8123, "10.0.0.2", PortMapping.Protocol.TCP)));
 * }</pre>
 * <p>
 * If all you need from the Cling UPnP stack is NAT port mapping, use the following idiom:
 * </p>
 * 
 * <pre>{@code
 * UpnpService upnpService = new UpnpServiceImpl(
 *     new PortMappingListener(new PortMapping(8123, "10.0.0.2", PortMapping.Protocol.TCP))
 * );
 * <p/>
 * upnpService.getControlPoint().search(new STAllHeader()); // Search for all devices
 * <p/>
 * upnpService.shutdown(); // When you no longer need the port mapping
 * }</pre>
 *
 * @author Christian Bauer
 * @author Amit Kumar Mondal - Code Refactoring
 */
public class PortMappingListener extends DefaultRegistryListener {

    private final Logger logger = LoggerFactory.getLogger(PortMappingListener.class);

    public static final DeviceType IGD_DEVICE_TYPE = new UDADeviceType("InternetGatewayDevice", 1);
    public static final DeviceType CONNECTION_DEVICE_TYPE = new UDADeviceType("WANConnectionDevice", 1);

    public static final ServiceType IP_SERVICE_TYPE = new UDAServiceType("WANIPConnection", 1);
    public static final ServiceType PPP_SERVICE_TYPE = new UDAServiceType("WANPPPConnection", 1);

    private static final int DEFAULT_MAX_GATEWAYS = 32;
    private static final int DEFAULT_REQUEST_TIMEOUT_SECONDS = 10;

    private final int maxGateways;

    protected PortMapping[] portMappings;

    // The key of the map is Service and equality is object identity, this is by-design. In order of discovery.
    // The monitor of a list is held while the port mappings of its service are added or deleted.
    // Port mappings are kept for each registry, this refers to those of the registry which was seen last.
    protected Map<Service<?, ?>, List<PortMapping>> activePortMappings = new LinkedHashMap<>();

    // In order of their first callback, registries which were collected are dropped
    private final List<RegistryState> registryStates = new ArrayList<>();

    /**
     * What the listener did for one registry. A registry which was shut down keeps its state for as long as it exists:
     * its late callbacks and the gateway operations it started end there, and can't change the state of the registry
     * of a UPnP service which was started after it.
     */
    private static final class RegistryState {
        private final WeakReference<Registry> registry;
        private final Map<Service<?, ?>, List<PortMapping>> activePortMappings = new LinkedHashMap<>();
        private final Map<Service<?, ?>, GatewaySetup> pendingSetups = new LinkedHashMap<>();
        private volatile boolean shuttingDown;
        private boolean gatewayLimitReported;

        private RegistryState(Registry registry) {
            this.registry = new WeakReference<>(registry);
        }
    }

    private static final class GatewaySetup {
        private final RegistryState state;
        private volatile boolean removed;
        private volatile boolean adding;

        private GatewaySetup(RegistryState state) {
            this.state = state;
        }
    }

    public PortMappingListener(PortMapping portMapping) {
        this(new PortMapping[] { portMapping });
    }

    public PortMappingListener(PortMapping[] portMappings) {
        this(portMappings, DEFAULT_MAX_GATEWAYS);
    }

    /**
     * @param portMappings port mappings to establish for an admitted gateway
     * @param maxGateways maximum number of gateways this listener may configure at once
     */
    public PortMappingListener(PortMapping[] portMappings, int maxGateways) {
        if (maxGateways < 1) {
            throw new IllegalArgumentException("maxGateways must be positive");
        }
        this.portMappings = portMappings;
        this.maxGateways = maxGateways;
    }

    /**
     * Time for a gateway to finish its current addition and then remove each mapping, using the default stream
     * client timeout per operation. Applications with different request timeouts can override this method.
     */
    protected Duration getShutdownTimeout() {
        return Duration.ofSeconds((portMappings.length + 1L) * DEFAULT_REQUEST_TIMEOUT_SECONDS);
    }

    // With the monitor of this listener. Registries are told apart by identity.
    private RegistryState stateOf(Registry registry) {
        for (Iterator<RegistryState> it = registryStates.iterator(); it.hasNext();) {
            RegistryState state = it.next();
            Registry known = state.registry.get();
            if (known == null) {
                it.remove();
            } else if (known == registry) {
                return state;
            }
        }
        RegistryState state = new RegistryState(registry);
        registryStates.add(state);
        activePortMappings = state.activePortMappings;
        return state;
    }

    @Override
    public void deviceAdded(Registry registry, Device device) {

        Service<?, ?> connectionService;
        if ((connectionService = discoverConnectionService(device)) == null) {
            return;
        }

        logger.debug("Activating port mappings on: {}", connectionService);

        final List<PortMapping> activeForService = new CopyOnWriteArrayList<>();
        GatewaySetup setup;

        // Not with the monitor of this listener: a service which doesn't respond would block the other services,
        // deviceRemoved() and beforeShutdown(). Only whoever deletes the port mappings of this service waits.
        synchronized (activeForService) {
            boolean admitted;
            synchronized (this) {
                RegistryState state = stateOf(registry);
                if (state.shuttingDown || state.activePortMappings.containsKey(connectionService)) {
                    return;
                }
                setup = new GatewaySetup(state);
                admitted = state.activePortMappings.size() < maxGateways;
                if (admitted) {
                    state.activePortMappings.put(connectionService, activeForService);
                    state.pendingSetups.put(connectionService, setup);
                } else if (state.gatewayLimitReported) {
                    logger.debug("Gateway limit reached, skipping port mappings on: {}", connectionService);
                    return;
                } else {
                    state.gatewayLimitReported = true;
                }
            }
            if (!admitted) {
                // Once for a registry and not for each of the gateways, there can be any number of them
                handleFailureMessage("Gateway limit of " + maxGateways
                        + " reached, not adding port mappings on further gateways, the first is: " + connectionService);
                return;
            }

            try {
                addPortMappings(registry, connectionService, activeForService, setup);
            } finally {
                finishSetup(registry, connectionService, activeForService, setup);
            }
        }
    }

    private void finishSetup(Registry registry, Service<?, ?> service, List<PortMapping> mappings, GatewaySetup setup) {
        RegistryState state = setup.state;
        synchronized (this) {
            if (!setup.removed || state.shuttingDown || mappings.isEmpty()) {
                state.pendingSetups.remove(service);
                if (mappings.isEmpty()) {
                    state.activePortMappings.remove(service, mappings);
                }
                return;
            }
        }

        // The gateway disappeared while an addition was in flight. It may still answer deletion requests.
        try {
            deletePortMappings(registry.getUpnpService().getControlPoint(), service, mappings,
                    System.nanoTime() + getShutdownTimeout().toNanos());
        } catch (RuntimeException e) {
            handleFailureMessage("Failed to delete port mappings on " + service + ": " + e);
        } finally {
            synchronized (this) {
                state.pendingSetups.remove(service);
                if (!state.shuttingDown || mappings.isEmpty()) {
                    state.activePortMappings.remove(service, mappings);
                }
            }
        }
        reportRemovedMappings(mappings.size());
    }

    private void addPortMappings(Registry registry, Service<?, ?> connectionService, List<PortMapping> activeForService,
            GatewaySetup setup) {
        for (PortMapping pm : portMappings) {
            if (setup.state.shuttingDown || setup.removed) {
                return;
            }
            // Until the gateway answered or the request timed out, which can be after the shutdown gave up
            setup.adding = true;
            try {
                new PortMappingAdd(connectionService, registry.getUpnpService().getControlPoint(), pm) {

                    @Override
                    public void success(ActionInvocation invocation) {
                        logger.debug("Port mapping added: {}", pm);
                        activeForService.add(pm);
                    }

                    @Override
                    public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                        handleFailureMessage("Failed to add port mapping: " + pm);
                        handleFailureMessage("Reason: " + defaultMsg);
                    }
                }.run(); // Synchronous!
            } catch (RuntimeException e) {
                // The action, its arguments and their datatypes are whatever the remote device described, the
                // mappings that have been added to it must still be remembered
                handleFailureMessage("Failed to add port mapping: " + pm);
                handleFailureMessage("Reason: " + e);
            } finally {
                setup.adding = false;
            }
        }
    }

    @Override
    public void deviceRemoved(Registry registry, Device device) {
        int remaining = 0;
        synchronized (this) {
            RegistryState state = stateOf(registry);
            for (Service<?, ?> service : device.findServices()) {
                GatewaySetup setup = state.pendingSetups.get(service);
                if (setup != null) {
                    setup.removed = true;
                } else {
                    List<PortMapping> mappings = state.activePortMappings.remove(service);
                    if (mappings != null) {
                        remaining += mappings.size();
                    }
                }
            }
        }
        reportRemovedMappings(remaining);
    }

    private void reportRemovedMappings(int remaining) {
        if (remaining > 0) {
            handleFailureMessage("Device disappeared, couldn't delete port mappings: " + remaining);
        }
    }

    @Override
    public void beforeShutdown(Registry registry) {
        Map<Service<?, ?>, List<PortMapping>> active;
        RegistryState state;
        synchronized (this) {
            state = stateOf(registry);
            if (state.shuttingDown) {
                return;
            }
            state.shuttingDown = true;
            active = new LinkedHashMap<>(state.activePortMappings);
        }
        if (active.isEmpty()) {
            return;
        }

        ControlPoint controlPoint = registry.getUpnpService().getControlPoint();
        long timeout = getShutdownTimeout().toNanos();
        long deadline = System.nanoTime() + timeout;
        List<Callable<Void>> cleanup = new ArrayList<>(active.size());
        active.forEach((service, mappings) -> cleanup.add(() -> {
            try {
                deletePortMappings(controlPoint, service, mappings, deadline);
            } catch (RuntimeException e) {
                handleFailureMessage("Failed to delete port mappings on " + service + ": " + e);
            }
            return null;
        }));

        // Every admitted gateway gets a worker. The workers cannot occupy the protocol executor they depend on.
        ExecutorService executor = Executors.newFixedThreadPool(Math.min(active.size(), maxGateways), runnable -> {
            Thread worker = new Thread(runnable, "jupnp-port-mapping-cleanup");
            worker.setDaemon(true);
            return worker;
        });
        boolean timedOut = false;
        try {
            List<Future<Void>> results = executor.invokeAll(cleanup, timeout, TimeUnit.NANOSECONDS);
            timedOut = results.stream().anyMatch(Future::isCancelled) || System.nanoTime() - deadline >= 0;
        } catch (InterruptedException e) {
            timedOut = true;
            Thread.currentThread().interrupt();
        } finally {
            executor.shutdownNow();
        }
        if (timedOut) {
            int remaining = active.values().stream().mapToInt(List::size).sum();
            if (remaining > 0) {
                handleFailureMessage("Shutdown ended before all port mappings were deleted: " + remaining);
            }
            // Nobody deletes the port mapping of an addition which the gateway completes from now on
            int pending = 0;
            synchronized (this) {
                for (GatewaySetup setup : state.pendingSetups.values()) {
                    if (setup.adding) {
                        pending++;
                    }
                }
            }
            if (pending > 0) {
                handleFailureMessage("Shutdown ended while port mappings were still being added: " + pending);
            }
        }
    }

    private void deletePortMappings(ControlPoint controlPoint, Service<?, ?> service,
            final List<PortMapping> activeForService, long deadline) {
        // Port mappings which deviceAdded() is still adding have to be deleted as well
        synchronized (activeForService) {
            for (final PortMapping pm : activeForService) {
                if (System.nanoTime() - deadline >= 0) {
                    return;
                }
                logger.debug("Trying to delete port mapping on IGD: {}", pm);
                try {
                    new PortMappingDelete(service, controlPoint, pm) {

                        @Override
                        public void success(ActionInvocation invocation) {
                            logger.debug("Port mapping deleted: {}", pm);
                            activeForService.remove(pm);
                        }

                        @Override
                        public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                            handleFailureMessage("Failed to delete port mapping: " + pm);
                            handleFailureMessage("Reason: " + defaultMsg);
                        }
                    }.run(); // Synchronous!
                } catch (RuntimeException e) {
                    // The action, its arguments and their datatypes are whatever the remote device described, it
                    // must not keep the other mappings from being deleted nor abort the shutdown of the registry
                    handleFailureMessage("Failed to delete port mapping: " + pm);
                    handleFailureMessage("Reason: " + e);
                }
            }
        }
    }

    protected Service<?, ?> discoverConnectionService(Device<?, ?, ?> device) {
        if (!device.getType().implementsVersion(IGD_DEVICE_TYPE)) {
            return null;
        }

        Device<?, ?, ?>[] connectionDevices = device.findDevices(CONNECTION_DEVICE_TYPE);
        if (connectionDevices.length == 0) {
            logger.debug("IGD doesn't support '{}': {}", CONNECTION_DEVICE_TYPE, device);
            return null;
        }

        Device<?, ?, ?> connectionDevice = connectionDevices[0];
        logger.debug("Using first discovered WAN connection device: {}", connectionDevice);

        Service<?, ?> ipConnectionService = connectionDevice.findService(IP_SERVICE_TYPE);
        Service<?, ?> pppConnectionService = connectionDevice.findService(PPP_SERVICE_TYPE);

        if (ipConnectionService == null && pppConnectionService == null) {
            logger.debug("IGD doesn't support IP or PPP WAN connection service: {}", device);
        }

        return ipConnectionService != null ? ipConnectionService : pppConnectionService;
    }

    protected void handleFailureMessage(String s) {
        // The reason is the error description the gateway sent
        logger.warn("{}", ModelUtil.toLogString(s));
    }
}
