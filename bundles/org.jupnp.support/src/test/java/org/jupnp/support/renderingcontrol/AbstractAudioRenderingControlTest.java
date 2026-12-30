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
package org.jupnp.support.renderingcontrol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.jupnp.model.types.UnsignedIntegerFourBytes;
import org.jupnp.model.types.UnsignedIntegerTwoBytes;
import org.jupnp.support.lastchange.LastChange;
import org.jupnp.support.model.Channel;
import org.jupnp.support.renderingcontrol.lastchange.RenderingControlLastChangeParser;
import org.jupnp.support.renderingcontrol.lastchange.RenderingControlVariable;

class AbstractAudioRenderingControlTest {

    private static final UnsignedIntegerFourBytes INSTANCE_ID = AbstractAudioRenderingControl.getDefaultInstanceID();

    @Test
    void currentStateIsReadableAfterSetVolumeWithoutValue() throws Exception {
        AbstractAudioRenderingControl service = new VolumeKeepingRenderingControl();
        // An empty argument of an action is null
        service.setVolume(INSTANCE_ID, Channel.Master.name(), null);

        LastChange written = new LastChange(new RenderingControlLastChangeParser());
        service.appendCurrentState(written, INSTANCE_ID);
        LastChange lc = new LastChange(new RenderingControlLastChangeParser(), written.toString());

        assertNull(lc.getEventedValue(INSTANCE_ID, RenderingControlVariable.Volume.class));
        assertEquals(true, lc.getEventedValue(INSTANCE_ID, RenderingControlVariable.Mute.class).getValue().getMute());
    }

    private static class VolumeKeepingRenderingControl extends AbstractAudioRenderingControl {

        private UnsignedIntegerTwoBytes volume = new UnsignedIntegerTwoBytes(50);

        @Override
        public boolean getMute(UnsignedIntegerFourBytes instanceId, String channelName) {
            return true;
        }

        @Override
        public void setMute(UnsignedIntegerFourBytes instanceId, String channelName, boolean desiredMute) {
        }

        @Override
        public UnsignedIntegerTwoBytes getVolume(UnsignedIntegerFourBytes instanceId, String channelName) {
            return volume;
        }

        @Override
        public void setVolume(UnsignedIntegerFourBytes instanceId, String channelName,
                UnsignedIntegerTwoBytes desiredVolume) {
            volume = desiredVolume;
        }

        @Override
        public UnsignedIntegerFourBytes[] getCurrentInstanceIds() {
            return new UnsignedIntegerFourBytes[] { INSTANCE_ID };
        }

        @Override
        protected Channel[] getCurrentChannels() {
            return new Channel[] { Channel.Master };
        }
    }
}
