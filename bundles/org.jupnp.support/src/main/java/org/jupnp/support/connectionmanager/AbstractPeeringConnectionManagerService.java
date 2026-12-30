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

import java.util.ArrayList;
import java.util.List;

import org.jupnp.binding.annotations.UpnpAction;
import org.jupnp.binding.annotations.UpnpInputArgument;
import org.jupnp.binding.annotations.UpnpOutputArgument;
import org.jupnp.controlpoint.ControlPoint;
import org.jupnp.internal.compat.java.beans.PropertyChangeSupport;
import org.jupnp.model.ServiceReference;
import org.jupnp.model.action.ActionException;
import org.jupnp.model.action.ActionInvocation;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.meta.Service;
import org.jupnp.model.types.ErrorCode;
import org.jupnp.model.types.UnsignedIntegerFourBytes;
import org.jupnp.model.types.csv.CSV;
import org.jupnp.support.connectionmanager.callback.ConnectionComplete;
import org.jupnp.support.connectionmanager.callback.PrepareForConnection;
import org.jupnp.support.model.ConnectionInfo;
import org.jupnp.support.model.ProtocolInfo;
import org.jupnp.support.model.ProtocolInfos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Support for setup and teardown of connections with a manager peer.
 * <p>
 * The number of active connections is limited by {@link #getMaxActiveConnections()}, by default to 32, override the
 * method to change the limit. The limit is shared by the connections a peer sets up with the
 * <code>PrepareForConnection</code> action, the connections this service sets up with
 * {@link #createConnectionWithPeer}, and the connections given to the constructor. When it is reached, no further
 * connection is set up:
 * </p>
 * <ul>
 * <li>The <code>PrepareForConnection</code> action fails with the error code 704
 * ({@link ConnectionManagerErrorCode#LOCAL_RESTRICTIONS}).</li>
 * <li>{@link #createConnectionWithPeer} does not call the peer, it calls {@link #peerFailure} with an invocation that
 * failed with the same error and without a response message, and returns <code>-1</code>.</li>
 * </ul>
 * <p>
 * A connection is only released by the <code>ConnectionComplete</code> action and by a successful
 * {@link #closeConnectionWithPeer}, connections do not expire. A peer that never completes the connections it has
 * prepared therefore keeps them occupied, and once these are as many as the limit, no other connection can be set
 * up.
 * </p>
 *
 * @author Christian Bauer
 * @author Alessio Gaeta
 * @author Amit Kumar Mondal - Code Refactoring
 */
public abstract class AbstractPeeringConnectionManagerService extends ConnectionManagerService {

    private final Logger logger = LoggerFactory.getLogger(AbstractPeeringConnectionManagerService.class);

    // The monitor of this service is not held while a peer is called, other threads can change the connections then.
    // The identifiers of the affected connections are not given to another connection in the meantime.
    private final List<Integer> reservedConnectionIDs = new ArrayList<>();
    private int connectionsInCreation;

    protected AbstractPeeringConnectionManagerService(ConnectionInfo... activeConnections) {
        super(activeConnections);
    }

    protected AbstractPeeringConnectionManagerService(ProtocolInfos sourceProtocolInfo, ProtocolInfos sinkProtocolInfo,
            ConnectionInfo... activeConnections) {
        super(sourceProtocolInfo, sinkProtocolInfo, activeConnections);
    }

    protected AbstractPeeringConnectionManagerService(PropertyChangeSupport propertyChangeSupport,
            ProtocolInfos sourceProtocolInfo, ProtocolInfos sinkProtocolInfo, ConnectionInfo... activeConnections) {
        super(propertyChangeSupport, sourceProtocolInfo, sinkProtocolInfo, activeConnections);
    }

    /**
     * The maximum number of active connections, including those a peer opens through the
     * <code>PrepareForConnection</code> action, override to change.
     * <p>
     * Any peer on the network can call <code>PrepareForConnection</code> and every connection is kept until it
     * is closed, so the number of connections has to be limited.
     * </p>
     *
     * @return The maximum size of the active connections map.
     */
    protected int getMaxActiveConnections() {
        return 32;
    }

    /**
     * The maximum length of the <code>RemoteProtocolInfo</code> and <code>PeerConnectionManager</code> arguments
     * of the <code>PrepareForConnection</code> action, override to change.
     * <p>
     * Both arguments are kept in the stored {@link ConnectionInfo} for as long as the connection is active.
     * </p>
     *
     * @return The maximum length of the string representation of each argument.
     */
    protected int getMaxArgumentLength() {
        return 1024;
    }

    private boolean atConnectionLimit() {
        return activeConnections.size() + connectionsInCreation >= getMaxActiveConnections();
    }

    /**
     * @return An identifier that is not used by an active connection, or by one that is currently created or closed.
     */
    protected synchronized int getNewConnectionId() {
        int currentHighestID = -1;
        for (int reservedID : reservedConnectionIDs) {
            currentHighestID = Math.max(currentHighestID, reservedID);
        }
        for (Integer key : activeConnections.keySet()) {
            if (key > currentHighestID) {
                currentHighestID = key;
            }
        }
        return ++currentHighestID;
    }

    protected void storeConnection(ConnectionInfo info) {
        CSV<UnsignedIntegerFourBytes> oldConnectionIDs;
        CSV<UnsignedIntegerFourBytes> newConnectionIDs;
        synchronized (this) {
            oldConnectionIDs = getCurrentConnectionIDs();
            activeConnections.put(info.getConnectionID(), info);
            newConnectionIDs = getCurrentConnectionIDs();
        }
        // Not while holding the monitor: the listener needs the lock of the service manager, which a thread that
        // executes an action holds while it waits for the monitor
        logger.debug("Connection stored, firing event: {}", info.getConnectionID());
        getPropertyChangeSupport().firePropertyChange("CurrentConnectionIDs", oldConnectionIDs, newConnectionIDs);
    }

    protected void removeConnection(int connectionID) {
        CSV<UnsignedIntegerFourBytes> oldConnectionIDs;
        CSV<UnsignedIntegerFourBytes> newConnectionIDs;
        synchronized (this) {
            oldConnectionIDs = getCurrentConnectionIDs();
            activeConnections.remove(connectionID);
            newConnectionIDs = getCurrentConnectionIDs();
        }
        // Not while holding the monitor, see storeConnection()
        logger.debug("Connection removed, firing event: {}", connectionID);
        getPropertyChangeSupport().firePropertyChange("CurrentConnectionIDs", oldConnectionIDs, newConnectionIDs);
    }

    @UpnpAction(out = {
            @UpnpOutputArgument(name = "ConnectionID", stateVariable = "A_ARG_TYPE_ConnectionID", getterName = "getConnectionID"),
            @UpnpOutputArgument(name = "AVTransportID", stateVariable = "A_ARG_TYPE_AVTransportID", getterName = "getAvTransportID"),
            @UpnpOutputArgument(name = "RcsID", stateVariable = "A_ARG_TYPE_RcsID", getterName = "getRcsID") })
    public synchronized ConnectionInfo prepareForConnection(
            @UpnpInputArgument(name = "RemoteProtocolInfo", stateVariable = "A_ARG_TYPE_ProtocolInfo") ProtocolInfo remoteProtocolInfo,
            @UpnpInputArgument(name = "PeerConnectionManager", stateVariable = "A_ARG_TYPE_ConnectionManager") ServiceReference peerConnectionManager,
            @UpnpInputArgument(name = "PeerConnectionID", stateVariable = "A_ARG_TYPE_ConnectionID") int peerConnectionId,
            @UpnpInputArgument(name = "Direction", stateVariable = "A_ARG_TYPE_Direction") String direction)
            throws ActionException {

        if (atConnectionLimit()) {
            throw new ConnectionManagerException(ConnectionManagerErrorCode.LOCAL_RESTRICTIONS,
                    "Maximum number of active connections reached: " + activeConnections.size());
        }
        if (remoteProtocolInfo != null && remoteProtocolInfo.toString().length() > getMaxArgumentLength()) {
            throw new ConnectionManagerException(ErrorCode.ARGUMENT_VALUE_INVALID, "RemoteProtocolInfo is too long");
        }
        if (peerConnectionManager != null && peerConnectionManager.toString().length() > getMaxArgumentLength()) {
            throw new ConnectionManagerException(ErrorCode.ARGUMENT_VALUE_INVALID, "PeerConnectionManager is too long");
        }

        int connectionId = getNewConnectionId();

        ConnectionInfo.Direction dir;
        try {
            dir = ConnectionInfo.Direction.valueOf(direction);
        } catch (Exception e) {
            throw new ConnectionManagerException(ErrorCode.ARGUMENT_VALUE_INVALID,
                    "Unsupported direction: " + direction);
        }

        logger.debug("Preparing for connection with local new ID {} and peer connection ID: {}", connectionId,
                peerConnectionId);

        ConnectionInfo newConnectionInfo = createConnection(connectionId, peerConnectionId, peerConnectionManager, dir,
                remoteProtocolInfo);

        storeConnection(newConnectionInfo);

        return newConnectionInfo;
    }

    @UpnpAction
    public synchronized void connectionComplete(
            @UpnpInputArgument(name = "ConnectionID", stateVariable = "A_ARG_TYPE_ConnectionID") int connectionID)
            throws ActionException {
        ConnectionInfo info = getCurrentConnectionInfo(connectionID);
        logger.debug("Closing connection ID {}", connectionID);
        closeConnection(info);
        removeConnection(connectionID);
    }

    /**
     * Generate a new local connection identifier, prepare the peer, store connection details.
     * <p>
     * The peer is not called if the local connection limit is reached, see {@link #getMaxActiveConnections()}. This
     * is reported like a failed call of the peer.
     * </p>
     * <p>
     * Do not call this method while holding the monitor of this service, for example in a <code>synchronized</code>
     * method: the peer decides how long it takes, and actions of this service could not be executed in the meantime.
     * </p>
     *
     * @return <code>-1</code> if the
     *         {@link #peerFailure(org.jupnp.model.action.ActionInvocation, org.jupnp.model.message.UpnpResponse, String)}
     *         method had to be called, otherwise the local identifier of the established connection.
     */
    public int createConnectionWithPeer(final ServiceReference localServiceReference, final ControlPoint controlPoint,
            final Service<?, ?> peerService, final ProtocolInfo protInfo, final ConnectionInfo.Direction direction) {

        // Reserve the new identifier and the place for the connection, then prepare the connection on the peer without
        // holding the monitor, then storeConnection()
        final Integer localConnectionID;
        final int activeConnectionCount;
        final boolean atConnectionLimit;
        synchronized (this) {
            localConnectionID = getNewConnectionId();
            activeConnectionCount = activeConnections.size() + connectionsInCreation;
            atConnectionLimit = atConnectionLimit();
            if (!atConnectionLimit) {
                reservedConnectionIDs.add(localConnectionID);
                connectionsInCreation++;
            }
        }

        try {
            return prepareConnectionWithPeer(localServiceReference, controlPoint, peerService, protInfo, direction,
                    localConnectionID, atConnectionLimit, activeConnectionCount);
        } finally {
            if (!atConnectionLimit) {
                synchronized (this) {
                    reservedConnectionIDs.remove(localConnectionID);
                    connectionsInCreation--;
                }
            }
        }
    }

    private int prepareConnectionWithPeer(final ServiceReference localServiceReference, final ControlPoint controlPoint,
            final Service<?, ?> peerService, final ProtocolInfo protInfo, final ConnectionInfo.Direction direction,
            final int localConnectionID, final boolean atConnectionLimit, final int activeConnectionCount) {

        final boolean[] failed = new boolean[1];
        final PrepareForConnection prepareForConnection = new PrepareForConnection(peerService, controlPoint, protInfo,
                localServiceReference, localConnectionID, direction) {
            @Override
            public void received(ActionInvocation<?> invocation, int peerConnectionID, int rcsID, int avTransportID) {
                ConnectionInfo info = new ConnectionInfo(localConnectionID, rcsID, avTransportID, protInfo,
                        peerService.getReference(), peerConnectionID, direction.getOpposite(), // If I prepared you for
                                                                                               // output, then I do
                                                                                               // input
                        ConnectionInfo.Status.OK);
                storeConnection(info);
            }

            @Override
            public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                AbstractPeeringConnectionManagerService.this.peerFailure(invocation, operation, defaultMsg);
                failed[0] = true;
            }
        };

        if (atConnectionLimit) {
            // The peer is not called. Callers expect that peerFailure() has been called when -1 is returned, so the
            // refusal is reported like the other failures: with the invocation, here the one that was not sent
            logger.debug("Maximum number of active connections reached: {}", activeConnectionCount);
            ActionInvocation<?> invocation = prepareForConnection.getActionInvocation();
            invocation.setFailure(new ConnectionManagerException(ConnectionManagerErrorCode.LOCAL_RESTRICTIONS,
                    "Maximum number of active connections reached: " + activeConnectionCount));
            prepareForConnection.failure(invocation, null, "Error: " + invocation.getFailure().getMessage());
        } else {
            logger.debug("Creating new connection ID {} with peer: {}", localConnectionID, peerService);
            prepareForConnection.run(); // Synchronous execution! We "reserved" a new connection ID earlier!
        }

        return failed[0] ? -1 : localConnectionID;
    }

    /**
     * Close the connection with the peer, remove the connection details.
     */
    public void closeConnectionWithPeer(ControlPoint controlPoint, Service<?, ?> peerService, int connectionID)
            throws ActionException {
        closeConnectionWithPeer(controlPoint, peerService, getCurrentConnectionInfo(connectionID));
    }

    /**
     * Close the connection with the peer, remove the connection details.
     * <p>
     * Do not call this method while holding the monitor of this service, see {@link #createConnectionWithPeer}.
     * </p>
     */
    public void closeConnectionWithPeer(final ControlPoint controlPoint, final Service<?, ?> peerService,
            final ConnectionInfo connectionInfo) throws ActionException {

        // While the peer is called without holding the monitor, the connection can also be closed by an action. Its
        // identifier stays reserved, so it is not another connection that is removed afterwards.
        final Integer connectionID = connectionInfo.getConnectionID();
        synchronized (this) {
            reservedConnectionIDs.add(connectionID);
        }
        logger.debug("Closing connection ID {} with peer: {}", connectionInfo.getConnectionID(), peerService);
        try {
            new ConnectionComplete(peerService, controlPoint, connectionInfo.getPeerConnectionID()) {

                @Override
                public void success(ActionInvocation invocation) {
                    removeConnection(connectionID);
                }

                @Override
                public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                    AbstractPeeringConnectionManagerService.this.peerFailure(invocation, operation, defaultMsg);
                }
            }.run(); // Synchronous execution!
        } finally {
            synchronized (this) {
                reservedConnectionIDs.remove(connectionID);
            }
        }
    }

    protected abstract ConnectionInfo createConnection(int connectionID, int peerConnectionId,
            ServiceReference peerConnectionManager, ConnectionInfo.Direction direction, ProtocolInfo protocolInfo)
            throws ActionException;

    protected abstract void closeConnection(ConnectionInfo connectionInfo);

    /**
     * Called when connection creation or closing with a peer failed.
     * <p>
     * This is the failure result of an action invocation on the peer's connection
     * management service, or of an invocation that was not sent to the peer because the local connection limit is
     * reached, see {@link #getMaxActiveConnections()}. The execution of the
     * {@link #createConnectionWithPeer(org.jupnp.model.ServiceReference, org.jupnp.controlpoint.ControlPoint, org.jupnp.model.meta.Service, org.jupnp.support.model.ProtocolInfo , org.jupnp.support.model.ConnectionInfo.Direction)}
     * and
     * {@link #closeConnectionWithPeer(org.jupnp.controlpoint.ControlPoint, org.jupnp.model.meta.Service, org.jupnp.support.model.ConnectionInfo)}
     * methods will block until this method completes handling any failure.
     * </p>
     *
     * @param invocation The underlying action invocation of the remote connection manager service, its failure has the
     *            error code 704 ({@link ConnectionManagerErrorCode#LOCAL_RESTRICTIONS}) if the local connection limit
     *            is reached.
     * @param operation The network message response if there was a response, or <code>null</code>.
     * @param defaultFailureMessage A user-friendly error message generated from the invocation exception and response.
     */
    protected abstract void peerFailure(ActionInvocation<?> invocation, UpnpResponse operation,
            String defaultFailureMessage);
}
