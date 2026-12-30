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
package org.jupnp.support.connectionmanager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.jupnp.binding.annotations.AnnotationLocalServiceBinder;
import org.jupnp.model.DefaultServiceManager;
import org.jupnp.model.ServiceManager;
import org.jupnp.model.ServiceReference;
import org.jupnp.model.action.ActionException;
import org.jupnp.model.action.ActionInvocation;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.DeviceIdentity;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;
import org.jupnp.model.types.ErrorCode;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDN;
import org.jupnp.support.model.ConnectionInfo;
import org.jupnp.support.model.ProtocolInfo;

class AbstractPeeringConnectionManagerServiceTest {

    private static final ProtocolInfo PROTOCOL_INFO = new ProtocolInfo("http-get:*:audio/mpeg:*");

    @Test
    void prepareForConnectionStopsAtTheConnectionLimit() throws Exception {
        PeeringService service = new PeeringService();
        int freeSlots = service.getMaxActiveConnections() - service.getCurrentConnectionIDs().size();

        for (int i = 0; i < freeSlots; i++) {
            service.prepareForConnection(PROTOCOL_INFO, null, 0, "Input");
        }

        ConnectionManagerException refused = assertThrows(ConnectionManagerException.class,
                () -> service.prepareForConnection(PROTOCOL_INFO, null, 0, "Input"));
        assertEquals(ConnectionManagerErrorCode.LOCAL_RESTRICTIONS.getCode(), refused.getErrorCode());
        assertEquals(service.getMaxActiveConnections(), service.getCurrentConnectionIDs().size());

        // Closing a connection frees a slot again
        service.connectionComplete(1);
        service.prepareForConnection(PROTOCOL_INFO, null, 0, "Input");
        assertEquals(service.getMaxActiveConnections(), service.getCurrentConnectionIDs().size());
    }

    @Test
    void reportsPeerFailureWithoutContactingPeerWhenLocalConnectionLimitIsReached() throws Exception {
        PeeringService service = new PeeringService() {
            @Override
            protected int getMaxActiveConnections() {
                return 1;
            }
        };
        service.prepareForConnection(PROTOCOL_INFO, null, 0, "Input");
        assertEquals(service.getMaxActiveConnections(), service.getCurrentConnectionIDs().size());

        // A peer that would accept the connection
        PeeringService peer = new PeeringService();
        LocalService<PeeringService> peerService = new AnnotationLocalServiceBinder().read(PeeringService.class);
        peerService.setManager(new DefaultServiceManager<>(peerService, PeeringService.class) {
            @Override
            protected PeeringService createServiceInstance() {
                return peer;
            }
        });
        ServiceReference localServiceReference = new ServiceReference(
                "uuid:local/urn:upnp-org:serviceId:ConnectionManager");

        assertEquals(-1, service.createConnectionWithPeer(localServiceReference, null, peerService, PROTOCOL_INFO,
                ConnectionInfo.Direction.Input));

        assertEquals(service.getMaxActiveConnections(), service.getCurrentConnectionIDs().size());
        assertEquals(0, peer.getCurrentConnectionIDs().size());
        // -1 means that the failure was reported, in the same way as a failure of the peer
        assertEquals(1, service.peerFailures.size());
        ActionInvocation<?> invocation = service.peerFailures.get(0);
        assertEquals("PrepareForConnection", invocation.getAction().getName());
        assertEquals(localServiceReference.toString(), invocation.getInput("PeerConnectionManager").getValue());
        assertEquals("Input", invocation.getInput("Direction").getValue());
        assertEquals(ConnectionManagerErrorCode.LOCAL_RESTRICTIONS.getCode(), invocation.getFailure().getErrorCode());
        assertNull(service.peerFailureResponses.get(0));
        assertEquals("Error: " + invocation.getFailure().getMessage(), service.peerFailureMessages.get(0));
    }

    @Test
    void contactsPeerBelowLocalConnectionLimit() throws Exception {
        PeeringService service = new PeeringService();
        PeeringService peer = new PeeringService();
        LocalService<PeeringService> peerService = new AnnotationLocalServiceBinder().read(PeeringService.class);
        peerService.setManager(new DefaultServiceManager<>(peerService, PeeringService.class) {
            @Override
            protected PeeringService createServiceInstance() {
                return peer;
            }
        });
        new LocalDevice(new DeviceIdentity(new UDN("peer")), new UDADeviceType("MediaRenderer", 1),
                new DeviceDetails("Peer"), peerService);

        assertEquals(0,
                service.createConnectionWithPeer(
                        new ServiceReference("uuid:local/urn:upnp-org:serviceId:ConnectionManager"), null, peerService,
                        PROTOCOL_INFO, ConnectionInfo.Direction.Input));

        assertEquals(1, service.getCurrentConnectionIDs().size());
        assertEquals(1, peer.getCurrentConnectionIDs().size());
        assertEquals(0, service.peerFailures.size());
    }

    /**
     * The peer decides how long it takes to prepare or complete a connection. Actions must be executed in the meantime,
     * and an action must not prevent that the changed connections are evented.
     */
    @Test
    void executesActionsAndFiresEventsWhilePeerIsCalled() throws Exception {
        PeeringService service = new PeeringService();
        LocalService<PeeringService> localService = createLocalService("local", service);
        PeeringService peer = new PeeringService();
        LocalService<PeeringService> peerService = createLocalService("peer", peer);
        List<String> events = new CopyOnWriteArrayList<>();
        localService.getManager().getPropertyChangeSupport().addPropertyChangeListener(event -> {
            if (ServiceManager.EVENTED_STATE_VARIABLES.equals(event.getPropertyName())) {
                for (Object value : (Collection<?>) event.getNewValue()) {
                    events.add(value.toString());
                }
            }
        });
        List<Boolean> executed = new CopyOnWriteArrayList<>();
        peer.work = () -> {
            ActionInvocation<LocalService> invocation = new ActionInvocation<>(
                    localService.getAction("GetProtocolInfo"));
            Thread controlPoint = new Thread(
                    () -> localService.getExecutor(invocation.getAction()).execute(invocation));
            controlPoint.start();
            try {
                controlPoint.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            executed.add(!controlPoint.isAlive() && invocation.getFailure() == null);
        };

        int connectionID = service.createConnectionWithPeer(localService.getReference(), null, peerService,
                PROTOCOL_INFO, ConnectionInfo.Direction.Input);
        assertEquals(List.of("0"), events);

        service.closeConnectionWithPeer(null, peerService, connectionID);
        assertEquals(List.of("0", ""), events);
        assertEquals(List.of(true, true), executed);
        assertEquals(0, service.peerFailures.size());
    }

    @Test
    void connectionInCreationKeepsItsIdentifierAndCountsForTheLimit() throws Exception {
        PeeringService service = new PeeringService() {
            @Override
            protected int getMaxActiveConnections() {
                return 2;
            }
        };
        PeeringService peer = new PeeringService();
        LocalService<PeeringService> peerService = createLocalService("peer", peer);
        List<Integer> otherConnectionIDs = new ArrayList<>();
        List<Integer> errorCodes = new ArrayList<>();
        peer.work = () -> {
            for (int i = 0; i < 2; i++) {
                try {
                    otherConnectionIDs
                            .add(service.prepareForConnection(PROTOCOL_INFO, null, 0, "Input").getConnectionID());
                } catch (ActionException e) {
                    errorCodes.add(e.getErrorCode());
                }
            }
        };

        int connectionID = service.createConnectionWithPeer(
                new ServiceReference("uuid:local/urn:upnp-org:serviceId:ConnectionManager"), null, peerService,
                PROTOCOL_INFO, ConnectionInfo.Direction.Input);

        assertEquals(0, connectionID);
        assertEquals(List.of(1), otherConnectionIDs);
        assertEquals(List.of(ConnectionManagerErrorCode.LOCAL_RESTRICTIONS.getCode()), errorCodes);
        assertEquals(2, service.getCurrentConnectionIDs().size());
    }

    /**
     * The action is optional, and the peer chooses what its service description contains.
     */
    @Test
    void peerWithoutPrepareForConnectionKeepsNothingReserved() throws Exception {
        PeeringService service = new PeeringService() {
            @Override
            protected int getMaxActiveConnections() {
                return 1;
            }
        };
        LocalService<ConnectionManagerService> peerService = new AnnotationLocalServiceBinder()
                .read(ConnectionManagerService.class);

        assertThrows(IllegalArgumentException.class,
                () -> service.createConnectionWithPeer(
                        new ServiceReference("uuid:local/urn:upnp-org:serviceId:ConnectionManager"), null, peerService,
                        PROTOCOL_INFO, ConnectionInfo.Direction.Input));

        assertEquals(0, service.getNewConnectionId());
        assertEquals(0, service.prepareForConnection(PROTOCOL_INFO, null, 0, "Input").getConnectionID());
    }

    /**
     * Anyone can complete a connection and prepare another one while the peer is still completing the first one, which
     * must not remove the other connection.
     */
    @Test
    void completedConnectionDoesNotRemoveAnotherConnection() throws Exception {
        PeeringService service = new PeeringService();
        PeeringService peer = new PeeringService();
        LocalService<PeeringService> peerService = createLocalService("peer", peer);
        int connectionID = service.createConnectionWithPeer(
                new ServiceReference("uuid:local/urn:upnp-org:serviceId:ConnectionManager"), null, peerService,
                PROTOCOL_INFO, ConnectionInfo.Direction.Input);
        List<ConnectionInfo> otherConnections = new ArrayList<>();
        peer.work = () -> {
            try {
                service.connectionComplete(connectionID);
                otherConnections.add(service.prepareForConnection(PROTOCOL_INFO, null, 0, "Input"));
            } catch (ActionException e) {
                throw new IllegalStateException(e);
            }
        };

        service.closeConnectionWithPeer(null, peerService, connectionID);

        assertEquals(1, otherConnections.size());
        assertEquals(1, service.getCurrentConnectionIDs().size());
        assertSame(otherConnections.get(0),
                service.getCurrentConnectionInfo(otherConnections.get(0).getConnectionID()));
        // No identifier stays reserved
        service.connectionComplete(otherConnections.get(0).getConnectionID());
        assertEquals(0, service.getNewConnectionId());
    }

    @Test
    void prepareForConnectionRejectsOversizedRemoteProtocolInfo() {
        PeeringService service = new PeeringService();
        int connections = service.getCurrentConnectionIDs().size();
        ProtocolInfo oversized = new ProtocolInfo(
                "http-get:*:audio/mpeg:" + "A".repeat(service.getMaxArgumentLength()));

        ConnectionManagerException refused = assertThrows(ConnectionManagerException.class,
                () -> service.prepareForConnection(oversized, null, 0, "Input"));
        assertEquals(ErrorCode.ARGUMENT_VALUE_INVALID.getCode(), refused.getErrorCode());
        assertEquals(connections, service.getCurrentConnectionIDs().size());
    }

    @Test
    void prepareForConnectionRejectsOversizedPeerConnectionManager() {
        PeeringService service = new PeeringService();
        int connections = service.getCurrentConnectionIDs().size();
        ServiceReference oversized = new ServiceReference(
                "uuid:" + "A".repeat(service.getMaxArgumentLength()) + "/urn:upnp-org:serviceId:ConnectionManager");

        ConnectionManagerException refused = assertThrows(ConnectionManagerException.class,
                () -> service.prepareForConnection(PROTOCOL_INFO, oversized, 0, "Input"));
        assertEquals(ErrorCode.ARGUMENT_VALUE_INVALID.getCode(), refused.getErrorCode());
        assertEquals(connections, service.getCurrentConnectionIDs().size());
    }

    private static LocalService<PeeringService> createLocalService(String udn, PeeringService implementation)
            throws Exception {
        LocalService<PeeringService> service = new AnnotationLocalServiceBinder().read(PeeringService.class);
        service.setManager(new DefaultServiceManager<>(service, PeeringService.class) {
            @Override
            protected PeeringService createServiceInstance() {
                return implementation;
            }
        });
        new LocalDevice(new DeviceIdentity(new UDN(udn)), new UDADeviceType("MediaRenderer", 1), new DeviceDetails(udn),
                service);
        return service;
    }

    static class PeeringService extends AbstractPeeringConnectionManagerService {

        // What this service does as the peer while it prepares or completes a connection
        volatile Runnable work = () -> {
        };

        final List<ActionInvocation<?>> peerFailures = new ArrayList<>();
        final List<UpnpResponse> peerFailureResponses = new ArrayList<>();
        final List<String> peerFailureMessages = new ArrayList<>();

        @Override
        protected ConnectionInfo createConnection(int connectionID, int peerConnectionId,
                ServiceReference peerConnectionManager, ConnectionInfo.Direction direction, ProtocolInfo protocolInfo) {
            work.run();
            return new ConnectionInfo(connectionID, 0, 0, protocolInfo, peerConnectionManager, peerConnectionId,
                    direction, ConnectionInfo.Status.OK);
        }

        @Override
        protected void closeConnection(ConnectionInfo connectionInfo) {
            work.run();
        }

        @Override
        protected void peerFailure(ActionInvocation<?> invocation, UpnpResponse operation,
                String defaultFailureMessage) {
            peerFailures.add(invocation);
            peerFailureResponses.add(operation);
            peerFailureMessages.add(defaultFailureMessage);
        }
    }
}
