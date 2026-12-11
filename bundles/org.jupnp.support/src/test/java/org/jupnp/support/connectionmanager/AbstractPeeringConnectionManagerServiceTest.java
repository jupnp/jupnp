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
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.jupnp.binding.annotations.AnnotationLocalServiceBinder;
import org.jupnp.model.DefaultServiceManager;
import org.jupnp.model.ServiceReference;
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

    static class PeeringService extends AbstractPeeringConnectionManagerService {

        final List<ActionInvocation<?>> peerFailures = new ArrayList<>();
        final List<UpnpResponse> peerFailureResponses = new ArrayList<>();
        final List<String> peerFailureMessages = new ArrayList<>();

        @Override
        protected ConnectionInfo createConnection(int connectionID, int peerConnectionId,
                ServiceReference peerConnectionManager, ConnectionInfo.Direction direction, ProtocolInfo protocolInfo) {
            return new ConnectionInfo(connectionID, 0, 0, protocolInfo, peerConnectionManager, peerConnectionId,
                    direction, ConnectionInfo.Status.OK);
        }

        @Override
        protected void closeConnection(ConnectionInfo connectionInfo) {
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
