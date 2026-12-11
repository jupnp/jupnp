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
package org.jupnp.support.contentdirectory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.support.model.DIDLContent;
import org.jupnp.support.model.container.MusicAlbum;
import org.jupnp.support.model.item.MusicTrack;
import org.jupnp.xml.SAXParser;

class DIDLParserConversionTest {

    private static final String DIDL_START = "<DIDL-Lite xmlns=\"" + DIDLContent.NAMESPACE_URI + "\""
            + " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">";
    private static final String MUSIC_TRACK = "<item id=\"1\" parentID=\"0\" restricted=\"1\">"
            + "<upnp:class>object.item.audioItem.musicTrack</upnp:class></item>";
    private static final String MUSIC_ALBUM = "<container id=\"2\" parentID=\"0\" restricted=\"1\">"
            + "<upnp:class>object.container.album.musicAlbum</upnp:class></container>";

    @Test
    void replacesGenericContainerAndItems() throws Exception {
        DIDLContent content = new DIDLParser().parse(DIDL_START + MUSIC_TRACK + MUSIC_ALBUM + "</DIDL-Lite>");

        assertEquals(1, content.getItems().size());
        assertInstanceOf(MusicTrack.class, content.getItems().get(0));
        assertEquals(1, content.getContainers().size());
        assertInstanceOf(MusicAlbum.class, content.getContainers().get(0));
    }

    @Test
    void replacesGenericContainerAndItemsOnceWhenRootElementNameIsRepeated() throws Exception {
        final AtomicInteger replacements = new AtomicInteger();
        final DIDLContent content = new DIDLContent() {
            @Override
            public void replaceGenericContainerAndItems() {
                replacements.incrementAndGet();
                super.replaceGenericContainerAndItems();
            }
        };
        final DIDLParser parser = new DIDLParser() {
            @Override
            protected RootHandler createRootHandler(DIDLContent instance, SAXParser parser) {
                return super.createRootHandler(content, parser);
            }
        };

        parser.parse(DIDL_START + MUSIC_TRACK + "<DIDL-Lite/>".repeat(100) + "<DIDL-Lite><DIDL-Lite/></DIDL-Lite>"
                + MUSIC_ALBUM + MUSIC_TRACK + "</DIDL-Lite>");

        assertEquals(1, replacements.get());
        assertEquals(2, content.getItems().size());
        assertInstanceOf(MusicTrack.class, content.getItems().get(0));
        assertInstanceOf(MusicTrack.class, content.getItems().get(1));
        assertEquals(1, content.getContainers().size());
        assertInstanceOf(MusicAlbum.class, content.getContainers().get(0));
    }
}
