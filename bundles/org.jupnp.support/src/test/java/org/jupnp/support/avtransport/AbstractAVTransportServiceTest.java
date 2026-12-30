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
package org.jupnp.support.avtransport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jupnp.model.types.UnsignedIntegerFourBytes;
import org.jupnp.support.avtransport.impl.AVTransportService;
import org.jupnp.support.avtransport.impl.AVTransportStateMachine;
import org.jupnp.support.avtransport.impl.state.AbstractState;
import org.jupnp.support.avtransport.lastchange.AVTransportLastChangeParser;
import org.jupnp.support.avtransport.lastchange.AVTransportVariable;
import org.jupnp.support.lastchange.LastChange;
import org.jupnp.support.model.AVTransport;
import org.jupnp.support.model.MediaInfo;
import org.jupnp.support.model.PositionInfo;
import org.jupnp.support.model.StorageMedium;
import org.jupnp.support.model.TransportAction;
import org.jupnp.support.model.TransportInfo;
import org.jupnp.support.model.TransportState;
import org.jupnp.util.statemachine.States;

class AbstractAVTransportServiceTest {

    private static final UnsignedIntegerFourBytes INSTANCE_ID = new UnsignedIntegerFourBytes(0);

    @Test
    void currentStateHasPlaySpeed() throws Exception {
        LastChange lc = currentStateAfterPlay("-1/2");

        assertEquals("-1/2", lc.getEventedValue(INSTANCE_ID, AVTransportVariable.TransportPlaySpeed.class).getValue());
    }

    @Test
    void currentStateIsReadableAfterPlayWithInvalidSpeed() throws Exception {
        // The speed is of 'string' datatype, a control point can send anything
        LastChange lc = currentStateAfterPlay("fast");

        assertNull(lc.getEventedValue(INSTANCE_ID, AVTransportVariable.TransportPlaySpeed.class));
        // The other values are still evented
        assertEquals(TransportState.PLAYING,
                lc.getEventedValue(INSTANCE_ID, AVTransportVariable.TransportState.class).getValue());
    }

    @Test
    void currentStateIsReadableAfterPlayWithoutSpeed() throws Exception {
        // An empty string argument of an action is null
        LastChange lc = currentStateAfterPlay(null);

        assertNull(lc.getEventedValue(INSTANCE_ID, AVTransportVariable.TransportPlaySpeed.class));
        assertEquals(TransportState.PLAYING,
                lc.getEventedValue(INSTANCE_ID, AVTransportVariable.TransportState.class).getValue());
    }

    /**
     * The URIs are of 'string' datatype as well, only some applications check them.
     */
    @ParameterizedTest
    @ValueSource(strings = { "unknown url", "http://192.0.2.1/a|b.mp3" })
    void currentStateIsReadableWithInvalidUris(String uri) throws Exception {
        LastChange lc = currentStateWithUris(uri);

        // Not evented as empty, that means there is no media
        assertNull(lc.getEventedValue(INSTANCE_ID, AVTransportVariable.AVTransportURI.class));
        assertNull(lc.getEventedValue(INSTANCE_ID, AVTransportVariable.CurrentTrackURI.class));
        assertNull(lc.getEventedValue(INSTANCE_ID, AVTransportVariable.NextAVTransportURI.class));
        assertEquals("1", lc.getEventedValue(INSTANCE_ID, AVTransportVariable.TransportPlaySpeed.class).getValue());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "")
    void currentStateIsReadableWithoutUris(String uri) throws Exception {
        LastChange lc = currentStateWithUris(uri);

        assertNull(lc.getEventedValue(INSTANCE_ID, AVTransportVariable.AVTransportURI.class).getValue());
        assertNull(lc.getEventedValue(INSTANCE_ID, AVTransportVariable.CurrentTrackURI.class).getValue());
        assertNull(lc.getEventedValue(INSTANCE_ID, AVTransportVariable.NextAVTransportURI.class).getValue());
        assertEquals("1", lc.getEventedValue(INSTANCE_ID, AVTransportVariable.TransportPlaySpeed.class).getValue());
    }

    private static LastChange currentStateWithUris(String uri) throws Exception {
        AVTransportService<AVTransport> service = new AVTransportService<>(SpeedKeepingStateMachine.class,
                SpeedKeepingState.class) {
            @Override
            public MediaInfo getMediaInfo(UnsignedIntegerFourBytes instanceId) {
                return new MediaInfo(uri, "", uri, "", new UnsignedIntegerFourBytes(1), "00:00:00",
                        StorageMedium.NETWORK);
            }

            @Override
            public PositionInfo getPositionInfo(UnsignedIntegerFourBytes instanceId) {
                return new PositionInfo(1, "", uri);
            }
        };
        service.play(INSTANCE_ID, "1");

        LastChange lc = new LastChange(new AVTransportLastChangeParser());
        service.appendCurrentState(lc, INSTANCE_ID);
        // What a subscriber reads from the initial event
        return new LastChange(new AVTransportLastChangeParser(), lc.toString());
    }

    private static LastChange currentStateAfterPlay(String speed) throws Exception {
        AVTransportService<AVTransport> service = new AVTransportService<>(SpeedKeepingStateMachine.class,
                SpeedKeepingState.class);
        service.play(INSTANCE_ID, speed);

        LastChange lc = new LastChange(new AVTransportLastChangeParser());
        service.appendCurrentState(lc, INSTANCE_ID);
        // What a subscriber reads from the initial event
        return new LastChange(new AVTransportLastChangeParser(), lc.toString());
    }

    @States(SpeedKeepingState.class)
    public interface SpeedKeepingStateMachine extends AVTransportStateMachine {
    }

    /**
     * Keeps the speed of "Play" as the current speed, like a renderer that answers "GetTransportInfo" with it.
     */
    public static class SpeedKeepingState extends AbstractState<AVTransport> {

        public SpeedKeepingState(AVTransport transport) {
            super(transport);
        }

        public Class<? extends AbstractState<?>> play(String speed) {
            getTransport().setTransportInfo(new TransportInfo(TransportState.PLAYING, speed));
            return SpeedKeepingState.class;
        }

        @Override
        public TransportAction[] getCurrentTransportActions() {
            return new TransportAction[] { TransportAction.Play };
        }
    }
}
