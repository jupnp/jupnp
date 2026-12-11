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
package org.jupnp.support.lastchange;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.jupnp.model.types.UnsignedIntegerFourBytes;
import org.jupnp.support.model.Channel;
import org.jupnp.support.renderingcontrol.lastchange.ChannelMute;
import org.jupnp.support.renderingcontrol.lastchange.ChannelVolume;
import org.jupnp.support.renderingcontrol.lastchange.RenderingControlLastChangeParser;
import org.jupnp.support.renderingcontrol.lastchange.RenderingControlVariable;

class LastChangeInstanceLookupTest {

    private static final int MANY_INSTANCES = 100000;

    private static String event(String instances) {
        return "<Event xmlns=\"" + RenderingControlLastChangeParser.NAMESPACE_URI + "\">" + instances + "</Event>";
    }

    private static UnsignedIntegerFourBytes id(long id) {
        return new UnsignedIntegerFourBytes(id);
    }

    private static RenderingControlVariable.Volume volume(int volume) {
        return new RenderingControlVariable.Volume(new ChannelVolume(Channel.Master, volume));
    }

    @Test
    void readsEveryInstanceOfEventWithManyInstances() {
        final StringBuilder instances = new StringBuilder();
        for (int i = 0; i < MANY_INSTANCES - 1; i++) {
            instances.append("<InstanceID val=\"").append(i).append("\"/>");
        }
        instances.append("<InstanceID val=\"").append(MANY_INSTANCES - 1)
                .append("\"><Volume channel=\"Master\" val=\"10\"/></InstanceID>");
        final String xml = event(instances.toString());

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            final LastChange lastChange = new LastChange(new RenderingControlLastChangeParser(), xml);
            final UnsignedIntegerFourBytes[] ids = lastChange.getInstanceIDs();
            assertEquals(MANY_INSTANCES, ids.length);
            int volumes = 0;
            for (UnsignedIntegerFourBytes id : ids) {
                if (lastChange.getEventedValue(id, RenderingControlVariable.Volume.class) != null) {
                    volumes++;
                }
            }
            assertEquals(1, volumes);
        });
    }

    @Test
    void readsEventWithManyRepetitionsOfOneInstance() {
        final String xml = event("<InstanceID val=\"0\"/>".repeat(MANY_INSTANCES - 1)
                + "<InstanceID val=\"0\"><Volume channel=\"Master\" val=\"10\"/></InstanceID>");

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            final LastChange lastChange = new LastChange(new RenderingControlLastChangeParser(), xml);
            final UnsignedIntegerFourBytes[] ids = lastChange.getInstanceIDs();
            assertArrayEquals(new UnsignedIntegerFourBytes[] { id(0) }, ids);
            assertEquals(10,
                    lastChange.getEventedValue(0, RenderingControlVariable.Volume.class).getValue().getVolume());
        });
    }

    @Test
    void repeatedInstanceIDContinuesInstance() throws Exception {
        final String xml = event("<InstanceID val=\"0\"><Volume channel=\"Master\" val=\"10\"/></InstanceID>"
                + "<InstanceID val=\"1\"><Volume channel=\"Master\" val=\"20\"/></InstanceID>"
                + "<InstanceID val=\"0\"><Volume channel=\"Master\" val=\"30\"/><Mute channel=\"Master\" val=\"1\"/>"
                + "</InstanceID>");

        final Event event = new RenderingControlLastChangeParser().parse(xml);

        assertEquals(2, event.getInstanceIDs().size());
        assertEquals(id(0), event.getInstanceIDs().get(0).getId());
        assertEquals(id(1), event.getInstanceIDs().get(1).getId());
        assertEquals(3, event.getInstanceID(id(0)).getValues().size());
        assertEquals(10, event.getEventedValue(id(0), RenderingControlVariable.Volume.class).getValue().getVolume());
        assertTrue(event.getEventedValue(id(0), RenderingControlVariable.Mute.class).getValue().getMute());
        assertEquals(20, event.getEventedValue(id(1), RenderingControlVariable.Volume.class).getValue().getVolume());
        assertNull(event.getEventedValue(id(1), RenderingControlVariable.Mute.class));
        assertNull(event.getEventedValue(id(2), RenderingControlVariable.Volume.class));
    }

    @Test
    void replacingAnInstanceAtTheSameIndexInvalidatesLookup() throws Exception {
        Event parsed = new RenderingControlLastChangeParser().parse(event("<InstanceID val=\"0\"/>"));
        InstanceID original = parsed.getInstanceID(id(0));
        original.getId().increment(false);
        assertSame(original, parsed.getInstanceID(id(0)));

        InstanceID replacement = new InstanceID(id(5));
        parsed.getInstanceIDs().subList(0, 1).set(0, replacement);
        assertNull(parsed.getInstanceID(id(0)));
        assertSame(replacement, parsed.getInstanceID(id(5)));
        replacement.getId().increment(false);
        assertSame(replacement, parsed.getInstanceID(id(6)));
    }

    @Test
    void lookupFollowsBulkChangesOfParsedInstanceList() throws Exception {
        final StringBuilder instances = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            instances.append("<InstanceID val=\"").append(i).append("\"/>");
        }
        final Event event = new RenderingControlLastChangeParser().parse(event(instances.toString()));
        final List<InstanceID> list = event.getInstanceIDs();
        final InstanceID two = event.getInstanceID(id(2));
        final InstanceID seven = event.getInstanceID(id(7));

        list.subList(3, 6).clear();
        assertEquals(7, list.size());
        assertNull(event.getInstanceID(id(4)));
        assertSame(seven, event.getInstanceID(id(7)));

        assertTrue(list.removeIf(instance -> instance.getId().getValue() == 0));
        assertNull(event.getInstanceID(id(0)));

        assertTrue(list.removeAll(List.of(event.getInstanceID(id(1)))));
        assertNull(event.getInstanceID(id(1)));

        assertTrue(list.retainAll(List.of(two, seven)));
        assertEquals(List.of(two, seven), list);
        assertNull(event.getInstanceID(id(9)));
        assertSame(two, event.getInstanceID(id(2)));

        final InstanceID added = new InstanceID(id(42));
        assertTrue(list.addAll(1, List.of(added)));
        assertEquals(List.of(two, added, seven), list);
        assertSame(added, event.getInstanceID(id(42)));
        assertSame(seven, event.getInstanceID(id(7)));

        // an iterator notices a bulk change
        final Iterator<InstanceID> iterator = list.iterator();
        list.subList(0, 1).clear();
        assertThrows(ConcurrentModificationException.class, iterator::next);

        list.clear();
        assertTrue(list.isEmpty());
        assertNull(event.getInstanceID(id(7)));
    }

    @Test
    void lookupFollowsChangesOfInstanceList() {
        final Event event = new Event();
        assertNull(event.getInstanceID(id(0)));

        final InstanceID first = new InstanceID(id(0));
        final RenderingControlVariable.Mute mute = new RenderingControlVariable.Mute(
                new ChannelMute(Channel.Master, true));
        final InstanceID second = new InstanceID(id(0), new ArrayList<>(List.of(mute)));
        event.getInstanceIDs().add(first);
        event.getInstanceIDs().add(second);
        assertSame(first, event.getInstanceID(id(0)));
        assertSame(mute, event.getEventedValue(id(0), RenderingControlVariable.Mute.class));

        event.getInstanceIDs().remove(first);
        assertSame(second, event.getInstanceID(id(0)));

        final RenderingControlVariable.Volume volume = volume(10);
        event.setEventedValue(id(1), volume);
        assertSame(volume, event.getEventedValue(id(1), RenderingControlVariable.Volume.class));

        event.clear();
        assertNull(event.getInstanceID(id(0)));
        assertNull(event.getEventedValue(id(1), RenderingControlVariable.Volume.class));

        final RenderingControlVariable.Volume changed = volume(20);
        event.setEventedValue(id(1), changed);
        assertSame(changed, event.getEventedValue(id(1), RenderingControlVariable.Volume.class));
    }
}
