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
import org.jupnp.model.message.header.ContentTypeHeader;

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

    @ParameterizedTest
    @ValueSource(strings = { "text/xml", "TEXT/XML", "Text/Xml; charset=\"utf-8\"", "text/XML" })
    void udaCompliantXmlContentTypeIsCaseInsensitive(String contentType) {
        ContentTypeHeader header = new ContentTypeHeader(contentType);
        assertTrue(header.isText());
        assertTrue(header.isUDACompliantXML());
    }

    @ParameterizedTest
    @ValueSource(strings = { "TEXT/XML; charset=\"utf-16\"", "Text/Plain; charset=\"utf-16\"" })
    void textBodyCharactersDecodeDeclaredCharsetRegardlessOfContentTypeCase(String contentType) {
        byte[] utf16Bom = { (byte) 0xFE, (byte) 0xFF };
        StreamResponseMessage message = new StreamResponseMessage(new UpnpResponse(UpnpResponse.Status.OK));
        message.getHeaders().add("Content-Type", contentType);
        message.setBodyCharacters(utf16Bom);

        assertTrue(message.isContentTypeText());
        assertEquals("", message.getBodyString());
        assertEquals(0, message.getBodyBytes().length);
    }
}
