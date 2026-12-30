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
package org.jupnp.model;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpMessage;
import org.jupnp.model.message.UpnpResponse;

class UpnpMessageTest {

    @Test
    void emptyBodyString() {
        StreamResponseMessage message = new StreamResponseMessage(new UpnpResponse(UpnpResponse.Status.OK));
        message.setBody("");

        assertEquals("", message.getBodyString());
        assertFalse(message.isBodyNonEmptyString());
    }

    @Test
    void bodyCharactersWithOnlyByteOrderMark() {
        StreamResponseMessage message = new StreamResponseMessage(new UpnpResponse(UpnpResponse.Status.OK));
        message.getHeaders().add("Content-Type", "text/xml; charset=\"utf-16\"");

        // The UTF-16 decoder consumes the byte order mark, the body has no characters
        message.setBodyCharacters(new byte[] { (byte) 0xFE, (byte) 0xFF });

        assertEquals("", message.getBodyString());
        assertFalse(message.isBodyNonEmptyString());
    }

    @Test
    void byteOrderMarkIsRemovedFromBodyString() {
        StreamResponseMessage message = new StreamResponseMessage(new UpnpResponse(UpnpResponse.Status.OK));
        message.setBody("\ufeff<foo/>");

        assertEquals("<foo/>", message.getBodyString());
        assertTrue(message.isBodyNonEmptyString());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "image/png", "application/octet-stream", "image/png; charset=?", "image/png; charset=\"\"",
            "image/png; charset=x-unknown" })
    void bytesOfBodyThatIsNoTextAreNotChanged(String contentType) {
        // Neither valid UTF-8 nor without byte order mark
        byte[] image = { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF, (byte) 0x89, 'P', 'N', 'G', (byte) 0xFF, 0 };
        StreamResponseMessage message = new StreamResponseMessage(new UpnpResponse(UpnpResponse.Status.OK));
        if (contentType != null) {
            message.getHeaders().add("Content-Type", contentType);
        }

        message.setBodyCharacters(image);
        assertEquals(UpnpMessage.BodyType.STRING, message.getBodyType());
        assertArrayEquals(image, message.getBodyBytes());

        message.setBody("other");
        assertArrayEquals("other".getBytes(StandardCharsets.UTF_8), message.getBodyBytes());
    }
}
