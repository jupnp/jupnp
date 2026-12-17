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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.jupnp.UpnpService;
import org.jupnp.UpnpServiceConfiguration;
import org.jupnp.model.action.ActionException;
import org.jupnp.model.action.ActionExecutor;
import org.jupnp.model.action.ActionInvocation;
import org.jupnp.model.meta.Action;
import org.jupnp.model.meta.ActionArgument;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.DeviceIdentity;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.meta.Service;
import org.jupnp.model.meta.StateVariable;
import org.jupnp.model.meta.StateVariableTypeDetails;
import org.jupnp.model.state.StateVariableAccessor;
import org.jupnp.model.types.Datatype;
import org.jupnp.model.types.ErrorCode;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDAServiceId;
import org.jupnp.model.types.UDAServiceType;
import org.jupnp.model.types.UDN;
import org.jupnp.registry.Registry;
import org.jupnp.support.model.PortMapping;

class PortMappingListenerTest {

    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final CountDownLatch neverAnswered = new CountDownLatch(1);
    private final List<String> failures = new CopyOnWriteArrayList<>();
    private Registry registry;

    @AfterEach
    void tearDown() {
        neverAnswered.countDown();
        executor.shutdownNow();
    }

    @Test
    void discoversVersionTwoInternetGatewayDevice() throws Exception {
        final RemoteService connectionService = new RemoteService(new UDAServiceType("WANIPConnection", 2),
                new UDAServiceId("WANIPConnection"), URI.create("service.xml"), URI.create("control"),
                URI.create("events"));
        final RemoteDevice gateway = gateway(connectionService);

        final Service<?, ?> discovered = new PortMappingListener(new PortMapping()).discoverConnectionService(gateway);

        assertSame(connectionService, discovered);
    }

    @Test
    void deviceAddedSurvivesServiceWithoutAddAction() throws Exception {
        final RemoteService connectionService = serviceWithoutActions();
        final RemoteDevice gateway = gateway(connectionService);
        final List<String> failures = new ArrayList<>();
        final PortMappingListener listener = listener(new PortMapping(), failures);

        assertDoesNotThrow(() -> listener.deviceAdded(registry(), gateway));

        // A gateway on which no port mapping was added isn't kept
        assertNull(listener.activePortMappings.get(connectionService));
        assertEquals(2, failures.size());
    }

    @Test
    void beforeShutdownContinuesAfterServiceWithoutDeleteAction() throws Exception {
        final PortMapping portMapping = new PortMapping();
        // The services are cleaned up in parallel
        final List<String> failures = new CopyOnWriteArrayList<>();
        final PortMappingListener listener = listener(portMapping, failures);
        // The field refers to the port mappings of the registry which the listener was called for last
        listener.deviceRemoved(registry(), gateway(serviceWithoutActions()));
        listener.activePortMappings.put(serviceWithoutActions(), new ArrayList<>(List.of(portMapping)));
        listener.activePortMappings.put(serviceWithoutActions(), new ArrayList<>(List.of(portMapping)));

        assertDoesNotThrow(() -> listener.beforeShutdown(registry()));

        // Two messages for each of the two services, the first one did not end the iteration
        assertEquals(4, failures.size());
    }

    private PortMappingListener listener(final PortMapping portMapping, final List<String> failures) {
        return new PortMappingListener(portMapping) {
            @Override
            protected void handleFailureMessage(final String s) {
                failures.add(s);
            }
        };
    }

    /**
     * What the descriptor of a remote service that declares neither AddPortMapping nor DeletePortMapping is turned
     * into.
     */
    private RemoteService serviceWithoutActions() throws Exception {
        return new RemoteService(new UDAServiceType("WANIPConnection", 1), new UDAServiceId("WANIPConnection"),
                URI.create("service.xml"), URI.create("control"), URI.create("events"));
    }

    private RemoteDevice gateway(final RemoteService connectionService) throws Exception {
        final RemoteDevice connectionDevice = new RemoteDevice(identity("connection"),
                new UDADeviceType("WANConnectionDevice", 2), new DeviceDetails("WAN connection"),
                new RemoteService[] { connectionService });
        final RemoteDevice wanDevice = new RemoteDevice(identity("wan"), new UDADeviceType("WANDevice", 2),
                new DeviceDetails("WAN device"), new RemoteService[0], new RemoteDevice[] { connectionDevice });
        return new RemoteDevice(identity("gateway"), new UDADeviceType("InternetGatewayDevice", 2),
                new DeviceDetails("Internet gateway"), new RemoteService[0], new RemoteDevice[] { wanDevice });
    }

    @Test
    void deletesPortMappingsOfAllGatewaysOnShutdown() throws Exception {
        final PortMappingListener listener = new PortMappingListener(
                new PortMapping[] { mapping(8123), mapping(8124) });
        final List<Gateway> gateways = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            final Gateway gateway = new Gateway("gateway-" + i, null);
            gateways.add(gateway);
            listener.deviceAdded(registry(), gateway.device);
            assertEquals(Set.of("8123", "8124"), gateway.forwardedPorts);
        }

        listener.beforeShutdown(registry());

        for (Gateway gateway : gateways) {
            assertEquals(Set.of(), gateway.forwardedPorts);
        }
    }

    @Test
    void shutdownDoesNotWaitForEveryGatewayInTurn() throws Exception {
        final PortMappingListener listener = listener();

        final List<Gateway> ignoreDelete = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            ignoreDelete.add(new Gateway("ignores-delete-" + i, "DeletePortMapping"));
        }
        final Gateway ignoresAdd = new Gateway("ignores-add", "AddPortMapping");
        final Gateway gateway = new Gateway("gateway", null);

        assertTimeoutPreemptively(Duration.ofSeconds(4), () -> {
            for (Gateway ignoresDelete : ignoreDelete) {
                listener.deviceAdded(registry(), ignoresDelete.device);
            }
            executor.execute(() -> listener.deviceAdded(registry(), ignoresAdd.device));
            assertTrue(ignoresAdd.ignored.await(10, TimeUnit.SECONDS));
            listener.deviceAdded(registry(), gateway.device);
            assertEquals(Set.of("8123"), gateway.forwardedPorts);

            listener.beforeShutdown(registry());
        });

        assertEquals(Set.of(), gateway.forwardedPorts);
        assertTrue(failures.contains("Shutdown ended before all port mappings were deleted: 8"), failures.toString());
        assertTrue(failures.contains("Shutdown ended while port mappings were still being added: 1"),
                failures.toString());
    }

    @Test
    void everyConfiguredGatewayGetsCleanupCapacity() throws Exception {
        PortMappingListener listener = new PortMappingListener(new PortMapping[] { mapping(8123) }, 2);
        Gateway first = new Gateway("first", null);
        Gateway second = new Gateway("second", null);
        Gateway extra = new Gateway("extra", null);
        listener.deviceAdded(registry(), first.device);
        listener.deviceAdded(registry(), second.device);
        listener.deviceAdded(registry(), extra.device);
        assertEquals(Set.of("8123"), first.forwardedPorts);
        assertEquals(Set.of("8123"), second.forwardedPorts);
        assertEquals(Set.of(), extra.forwardedPorts);

        listener.beforeShutdown(registry());
        listener.deviceAdded(registry(), extra.device);
        assertEquals(Set.of(), first.forwardedPorts);
        assertEquals(Set.of(), second.forwardedPorts);
        assertEquals(Set.of(), extra.forwardedPorts);
    }

    @Test
    void shutdownAsksRemainingGatewaysWhenDeletingThrows() throws Exception {
        final PortMappingListener listener = listener();

        // More of them than gateways are asked at the same time
        for (int i = 0; i < 8; i++) {
            final Gateway broken = new Gateway("broken-" + i, null);
            broken.deleteThrows = true;
            listener.deviceAdded(registry(), broken.device);
        }
        final Gateway gateway = new Gateway("gateway", null);
        listener.deviceAdded(registry(), gateway.device);
        assertEquals(Set.of("8123"), gateway.forwardedPorts);

        listener.beforeShutdown(registry());

        assertEquals(Set.of(), gateway.forwardedPorts);
        // Two messages for each of them
        assertEquals(16, failures.size(), failures.toString());
    }

    @Test
    void cleansUpWhenGatewayDisappearsDuringAddition() throws Exception {
        PortMappingListener listener = new PortMappingListener(new PortMapping[] { mapping(8123), mapping(8124) }, 1);
        Gateway disappearing = new Gateway("disappearing", null);
        Gateway next = new Gateway("next", null);
        disappearing.resumeAdd = new CountDownLatch(1);
        Registry registry = registry();

        Future<?> adding = executor.submit(() -> listener.deviceAdded(registry, disappearing.device));
        try {
            assertTrue(disappearing.addStarted.await(5, TimeUnit.SECONDS));
            listener.deviceRemoved(registry, disappearing.device);
            listener.deviceAdded(registry, next.device);
            assertEquals(Set.of(), next.forwardedPorts);
        } finally {
            disappearing.resumeAdd.countDown();
        }
        adding.get(5, TimeUnit.SECONDS);

        assertEquals(Set.of(), disappearing.forwardedPorts);
        listener.deviceAdded(registry, next.device);
        assertEquals(Set.of("8123", "8124"), next.forwardedPorts);
        listener.beforeShutdown(registry);
        assertEquals(Set.of(), next.forwardedPorts);
    }

    @Test
    void reportsGatewayLimitOnce() throws Exception {
        PortMappingListener listener = new PortMappingListener(new PortMapping[] { mapping(8123) }, 2) {
            @Override
            protected void handleFailureMessage(final String s) {
                failures.add(s);
            }
        };
        for (int i = 0; i < 2; i++) {
            listener.deviceAdded(registry(), new Gateway("admitted-" + i, null).device);
        }
        assertEquals(List.of(), failures);

        for (int i = 0; i < 3; i++) {
            Gateway skipped = new Gateway("skipped-" + i, null);
            listener.deviceAdded(registry(), skipped.device);
            assertEquals(Set.of(), skipped.forwardedPorts);
        }

        assertEquals(1, failures.size(), failures.toString());
        assertTrue(failures.get(0).startsWith("Gateway limit of 2 reached"), failures.toString());
    }

    @Test
    void mapsPortsAgainForNewRegistryAfterShutdown() throws Exception {
        PortMappingListener listener = new PortMappingListener(new PortMapping[] { mapping(8123) }, 1) {
            @Override
            protected void handleFailureMessage(final String s) {
                failures.add(s);
            }
        };
        Registry first = newRegistry();
        Registry second = newRegistry();
        Gateway keepsMapping = new Gateway("keeps-mapping", null);
        keepsMapping.deleteThrows = true;
        listener.deviceAdded(first, keepsMapping.device);
        assertEquals(Set.of("8123"), keepsMapping.forwardedPorts);
        listener.beforeShutdown(first);
        listener.afterShutdown();
        failures.clear();

        // The mapping which the first registry couldn't delete doesn't count for the limit of the second
        Gateway gateway = new Gateway("gateway", null);
        listener.deviceAdded(second, gateway.device);
        assertEquals(Set.of("8123"), gateway.forwardedPorts);

        // Late callbacks of the registry which was shut down
        Gateway late = new Gateway("late", null);
        listener.deviceAdded(first, late.device);
        listener.deviceRemoved(first, gateway.device);
        listener.beforeShutdown(first);
        assertEquals(Set.of(), late.forwardedPorts);
        assertEquals(Set.of("8123"), gateway.forwardedPorts);

        listener.beforeShutdown(second);
        assertEquals(Set.of(), gateway.forwardedPorts);
        assertEquals(List.of(), failures);
    }

    @Test
    void additionOfRegistryWhichWasShutDownDoesNotContinueForItsSuccessor() throws Exception {
        PortMappingListener listener = new PortMappingListener(new PortMapping[] { mapping(8123), mapping(8124) }) {
            @Override
            protected Duration getShutdownTimeout() {
                return Duration.ofMillis(100);
            }

            @Override
            protected void handleFailureMessage(final String s) {
                failures.add(s);
            }
        };
        Registry first = newRegistry();
        Registry second = newRegistry();
        Gateway slow = new Gateway("slow", null);
        slow.resumeAdd = new CountDownLatch(1);
        Gateway gateway = new Gateway("gateway", null);

        Future<?> adding = executor.submit(() -> listener.deviceAdded(first, slow.device));
        try {
            assertTrue(slow.addStarted.await(5, TimeUnit.SECONDS));
            listener.beforeShutdown(first);
            listener.afterShutdown();
            assertEquals(List.of("Shutdown ended while port mappings were still being added: 1"), failures);

            listener.deviceAdded(second, gateway.device);
            assertEquals(Set.of("8123", "8124"), gateway.forwardedPorts);
        } finally {
            slow.resumeAdd.countDown();
        }
        adding.get(5, TimeUnit.SECONDS);

        // The addition in flight completed, the next one wasn't started although the listener is in use again
        assertEquals(Set.of("8123"), slow.forwardedPorts);
        listener.beforeShutdown(second);
        assertEquals(Set.of(), gateway.forwardedPorts);
    }

    /**
     * An InternetGatewayDevice which keeps its port mappings, or never answers the ignored action.
     */
    private class Gateway {
        final Set<String> forwardedPorts = ConcurrentHashMap.newKeySet();
        final CountDownLatch ignored = new CountDownLatch(1);
        final CountDownLatch addStarted = new CountDownLatch(1);
        final LocalDevice device;
        volatile CountDownLatch resumeAdd;
        volatile boolean deleteThrows;

        Gateway(final String name, final String ignoredAction) throws Exception {
            final Map<Action, ActionExecutor> actions = new HashMap<>();
            actions.put(new Action("AddPortMapping",
                    new ActionArgument[] { input("NewExternalPort", "ExternalPort"), input("NewProtocol", "Protocol"),
                            input("NewInternalClient", "InternalClient"), input("NewInternalPort", "InternalPort"),
                            input("NewLeaseDuration", "LeaseDuration"), input("NewEnabled", "Enabled") }),
                    invocation -> {
                        CountDownLatch resume = resumeAdd;
                        if (resume != null) {
                            addStarted.countDown();
                            try {
                                if (!resume.await(5, TimeUnit.SECONDS)) {
                                    throw new IllegalStateException("Test did not resume the gateway");
                                }
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException(e);
                            }
                        }
                        if (answers("AddPortMapping", ignoredAction, invocation)) {
                            forwardedPorts.add(invocation.getInput("NewExternalPort").toString());
                        }
                    });
            actions.put(new Action("DeletePortMapping", new ActionArgument[] { input("NewExternalPort", "ExternalPort"),
                    input("NewProtocol", "Protocol") }), invocation -> {
                        if (deleteThrows) {
                            throw new IllegalStateException(name + " is broken");
                        }
                        if (answers("DeletePortMapping", ignoredAction, invocation)) {
                            forwardedPorts.remove(invocation.getInput("NewExternalPort").toString());
                        }
                    });
            final Map<StateVariable, StateVariableAccessor> variables = new HashMap<>();
            for (String variable : new String[] { "ExternalPort", "InternalPort", "LeaseDuration" }) {
                variables.put(variable(variable, Datatype.Builtin.UI4.getDatatype()), null);
            }
            for (String variable : new String[] { "Protocol", "InternalClient" }) {
                variables.put(variable(variable, Datatype.Builtin.STRING.getDatatype()), null);
            }
            variables.put(variable("Enabled", Datatype.Builtin.BOOLEAN.getDatatype()), null);

            final LocalService<?> connectionService = new LocalService<>(new UDAServiceType("WANIPConnection", 1),
                    new UDAServiceId("WANIPConn1"), actions, variables, Set.of(), false);
            final LocalDevice connectionDevice = new LocalDevice(new DeviceIdentity(new UDN(name + "-connection")),
                    new UDADeviceType("WANConnectionDevice", 1), new DeviceDetails(name + " connection"),
                    connectionService);
            device = new LocalDevice(new DeviceIdentity(new UDN(name)), new UDADeviceType("InternetGatewayDevice", 1),
                    new DeviceDetails(name), new LocalService[0], new LocalDevice[] { connectionDevice });
        }

        private boolean answers(final String action, final String ignoredAction,
                final ActionInvocation<LocalService> invocation) {
            if (!action.equals(ignoredAction)) {
                return true;
            }
            ignored.countDown();
            try {
                neverAnswered.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            invocation.setFailure(new ActionException(ErrorCode.ACTION_FAILED, "No response received"));
            return false;
        }
    }

    private PortMappingListener listener() {
        return new PortMappingListener(mapping(8123)) {
            @Override
            protected Duration getShutdownTimeout() {
                return Duration.ofSeconds(1);
            }

            @Override
            protected void handleFailureMessage(final String s) {
                failures.add(s);
            }
        };
    }

    private PortMapping mapping(final int port) {
        return new PortMapping(port, "192.168.1.99", PortMapping.Protocol.TCP);
    }

    private StateVariable variable(final String name, final Datatype<?> datatype) {
        return new StateVariable(name, new StateVariableTypeDetails(datatype));
    }

    private ActionArgument input(final String name, final String stateVariable) {
        return new ActionArgument(name, stateVariable, ActionArgument.Direction.IN);
    }

    /**
     * As much of the UPnP service as the listener needs for the services of local devices.
     */
    private Registry registry() {
        if (registry == null) {
            registry = newRegistry();
        }
        return registry;
    }

    private Registry newRegistry() {
        final UpnpServiceConfiguration configuration = stub(UpnpServiceConfiguration.class,
                Map.of("getSyncProtocolExecutorService", executor));
        final UpnpService upnpService = stub(UpnpService.class, Map.of());
        return stub(Registry.class, Map.of("getUpnpService", upnpService, "getConfiguration", configuration));
    }

    private <T> T stub(final Class<T> type, final Map<String, Object> results) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> results.get(method.getName())));
    }

    private RemoteDeviceIdentity identity(final String name) throws Exception {
        final URL descriptorUrl = new URL("http://127.0.0.1/" + name + ".xml");
        final InetAddress localAddress = InetAddress.getLoopbackAddress();
        return new RemoteDeviceIdentity(new UDN("uuid:" + name), 1800, descriptorUrl, null, localAddress);
    }
}
