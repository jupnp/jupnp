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
package org.jupnp.gena;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.RemoteGENASubscription;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.state.StateVariableValue;
import org.jupnp.model.types.UnsignedIntegerFourBytes;

/**
 * Tests how the sequence (SEQ header) of the events of a remote service is handled.
 */
class OutgoingSubscriptionSequenceTest {

    private static final long MAX_SEQUENCE = 4294967295L;

    private RemoteService service;
    private TestSubscription subscription;

    @BeforeEach
    void setUp() throws Exception {
        service = SampleData.getFirstService(SampleData.createRemoteDevice());
        subscription = new TestSubscription(service);
    }

    @Test
    void consecutiveEventsAreReceived() {
        receive(0, 1, 2);

        assertEquals(List.of(0L, 1L, 2L), subscription.receivedSequences);
        assertEquals(List.of(), subscription.missedEvents);
    }

    @Test
    void missedEventsAreReported() {
        receive(0, 1, 4);

        assertEquals(List.of(0L, 1L, 4L), subscription.receivedSequences);
        assertEquals(List.of(2), subscription.missedEvents);
    }

    @Test
    void outdatedEventsAreIgnored() {
        receive(0, 1, 1, 0, 2, 1);

        assertEquals(List.of(0L, 1L, 2L), subscription.receivedSequences);
        assertEquals(List.of(), subscription.missedEvents);
    }

    /**
     * Some devices don't increment the sequence, see <a href="https://github.com/jupnp/jupnp/issues/243">#243</a>.
     */
    @Test
    void eventsAreReceivedWhenSequenceIsAlwaysZero() {
        receiveStatus(0, false);
        assertEquals("0", subscription.getCurrentValues().get("Status").toString());

        receiveStatus(0, true);
        assertEquals("1", subscription.getCurrentValues().get("Status").toString());

        receiveStatus(0, false);
        assertEquals("0", subscription.getCurrentValues().get("Status").toString());

        assertEquals(List.of(0L, 0L, 0L), subscription.receivedSequences);
        assertEquals(List.of(), subscription.missedEvents);
    }

    /**
     * The sequence wraps to 1, as 0 is reserved for the initial event.
     */
    @Test
    void sequenceWrapsToOne() {
        receive(MAX_SEQUENCE - 1, MAX_SEQUENCE, 1, 2);

        assertEquals(List.of(MAX_SEQUENCE - 1, MAX_SEQUENCE, 1L, 2L), subscription.receivedSequences);
        assertEquals(List.of(), subscription.missedEvents);
    }

    @Test
    void missedEventsAreReportedWhenFirstEventAfterWrapIsLost() {
        receive(MAX_SEQUENCE - 1, MAX_SEQUENCE, 2, 3);

        assertEquals(List.of(MAX_SEQUENCE - 1, MAX_SEQUENCE, 2L, 3L), subscription.receivedSequences);
        assertEquals(List.of(1), subscription.missedEvents);
    }

    @Test
    void missedEventsAreReportedWhenLastEventBeforeWrapIsLost() {
        receive(MAX_SEQUENCE - 1, 1, 2);

        assertEquals(List.of(MAX_SEQUENCE - 1, 1L, 2L), subscription.receivedSequences);
        assertEquals(List.of(1), subscription.missedEvents);
    }

    @Test
    void outdatedEventsAreIgnoredAfterWrap() {
        receive(MAX_SEQUENCE - 1, 1, MAX_SEQUENCE, 0, 1, 2);

        assertEquals(List.of(MAX_SEQUENCE - 1, 1L, 2L), subscription.receivedSequences);
        assertEquals(List.of(1), subscription.missedEvents);
    }

    /**
     * There are no events before the initial event, so a high sequence can't be outdated.
     */
    @Test
    void highSequenceIsReceivedAfterInitialEvent() {
        receive(0, MAX_SEQUENCE, 1);

        assertEquals(List.of(0L, MAX_SEQUENCE, 1L), subscription.receivedSequences);
        assertEquals(List.of(Integer.MAX_VALUE), subscription.missedEvents);
    }

    private void receive(long... sequences) {
        for (long sequence : sequences) {
            subscription.receive(new UnsignedIntegerFourBytes(sequence), List.of());
        }
    }

    private void receiveStatus(long sequence, boolean status) {
        subscription.receive(new UnsignedIntegerFourBytes(sequence),
                List.of(new StateVariableValue<>(service.getStateVariable("Status"), status)));
    }

    private static class TestSubscription extends RemoteGENASubscription {

        private final List<Long> receivedSequences = new ArrayList<>();
        private final List<Integer> missedEvents = new ArrayList<>();

        TestSubscription(RemoteService service) {
            super(service, 180);
        }

        @Override
        public void established() {
        }

        @Override
        public void eventReceived() {
            receivedSequences.add(getCurrentSequence().getValue());
        }

        @Override
        public void eventsMissed(int numberOfMissedEvents) {
            missedEvents.add(numberOfMissedEvents);
        }

        @Override
        public void invalidMessage(UnsupportedDataException e) {
        }

        @Override
        public void failed(UpnpResponse responseStatus) {
        }

        @Override
        public void ended(CancelReason reason, UpnpResponse responseStatus) {
        }
    }
}
