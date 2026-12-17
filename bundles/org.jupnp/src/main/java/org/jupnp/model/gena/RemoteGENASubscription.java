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
package org.jupnp.model.gena;

import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.jupnp.internal.compat.java.beans.PropertyChangeSupport;
import org.jupnp.model.Location;
import org.jupnp.model.Namespace;
import org.jupnp.model.NetworkAddress;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.state.StateVariableValue;
import org.jupnp.model.types.UnsignedIntegerFourBytes;
import org.jupnp.model.types.UnsignedVariableInteger.Bits;
import org.jupnp.util.SpecificationViolationReporter;

/**
 * An outgoing subscription to a remote service.
 * <p>
 * Once established, calls its {@link #eventReceived()} method whenever an event has
 * been received from the remote service.
 * </p>
 *
 * @author Christian Bauer
 * @author Jochen Hiller - Changed to use Compact2 compliant Java Beans
 */
public abstract class RemoteGENASubscription extends GENASubscription<RemoteService> {

    private boolean terminated;
    private boolean repeatedZeroReported;

    protected PropertyChangeSupport propertyChangeSupport = new PropertyChangeSupport(this);

    protected RemoteGENASubscription(RemoteService service, int requestedDurationSeconds) {
        super(service, requestedDurationSeconds);
    }

    public URL getEventSubscriptionURL() {
        return getService().getDevice().normalizeServiceURI(getService().getEventSubscriptionURI());
    }

    public List<URL> getEventCallbackURLs(List<NetworkAddress> activeStreamServers, Namespace namespace) {
        List<URL> callbackURLs = new ArrayList<>();
        for (NetworkAddress activeStreamServer : activeStreamServers) {
            callbackURLs
                    .add(new Location(activeStreamServer, namespace.getEventCallbackPathString(getService())).getURL());
        }
        return callbackURLs;
    }

    /*
     * The following four methods should always be called in an independent thread, not within the
     * message receiving thread. Otherwise the user who implements the abstract delegate methods can
     * block the network communication.
     */

    public synchronized void establish() {
        if (!terminated) {
            established();
        }
    }

    public synchronized void fail(UpnpResponse responseStatus) {
        failed(responseStatus);
    }

    public synchronized void end(CancelReason reason, UpnpResponse response) {
        if (!terminated) {
            terminated = true;
            ended(reason, response);
        }
    }

    public synchronized void receive(UnsignedIntegerFourBytes sequence, Collection<StateVariableValue> newValues) {
        if (terminated) {
            return;
        }

        if (this.currentSequence != null) {
            long current = this.currentSequence.getValue();
            long received = sequence.getValue();

            if (current == 0 && received == 0) {
                // TODO: UPNP VIOLATION: Some devices send all events with sequence 0 (#243)
                // As no later event has been received, this event can't be outdated. It can be the initial event that
                // is sent again, but then it has the same values.
                if (!repeatedZeroReported) {
                    repeatedZeroReported = true;
                    SpecificationViolationReporter.report("Received several events with sequence 0 from device: {}",
                            getService().getDevice());
                }
            } else {
                long distance = getSequenceDistance(current, received);
                if (distance <= 0) {
                    return;
                }
                if (distance > 1) {
                    eventsMissed((int) Math.min(distance - 1, Integer.MAX_VALUE));
                }
            }
        }

        this.currentSequence = sequence;

        for (StateVariableValue newValue : newValues) {
            currentValues.put(newValue.getStateVariable().getName(), newValue);
        }

        eventReceived();
    }

    /**
     * Returns how many events the received sequence is ahead of the current sequence. It is negative or zero when the
     * received event is outdated.
     * <p>
     * The sequence wraps from its maximum value to 1, as 0 is reserved for the initial event. Events can be lost or
     * delayed at the wrap, so the shortest distance between the sequences determines which one is newer.
     * </p>
     */
    private static long getSequenceDistance(long current, long received) {
        long max = Bits.THIRTYTWO.getMaxValue();
        long distance = received - current;
        if (received != 0 && distance < -(max / 2)) {
            return distance + max;
        }
        if (current != 0 && distance > max / 2) {
            return distance - max;
        }
        return distance;
    }

    public abstract void invalidMessage(UnsupportedDataException e);

    public abstract void failed(UpnpResponse responseStatus);

    public abstract void ended(CancelReason reason, UpnpResponse responseStatus);

    public abstract void eventsMissed(int numberOfMissedEvents);

    @Override
    public String toString() {
        return "(SID: " + getSubscriptionId() + ") " + getService();
    }
}
