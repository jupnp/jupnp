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
package org.jupnp.transport.spi;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.header.UpnpHeader;

class UpnpStreamTest {

    private final UpnpStream stream = new UpnpStream(null) {
        @Override
        public void run() {
        }
    };

    @ParameterizedTest
    @ValueSource(strings = { "192.168.1.10", "192.168.1.10:8080", " 192.168.1.10:8080 ", "localhost", "LocalHost:8080",
            "[::1]", "[::1]:8080", "[2001:DB8:0:0:0:0:0:10]:8080", "[fe80::1%25eth0]:8080" })
    void hostHeaderWithIPLiteralIsAcceptable(String host) {
        assertTrue(stream.isHostHeaderAcceptable(request(host)));
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "device.example", "device.example:8080", "192.168.1.10.example:8080", "127.1:8080",
            "256.1.1.1:8080", "[abc]:8080", "[::1]:", "192.168.1.10:123456", "192.168.1.10:8080:8080" })
    void hostHeaderWithHostNameIsNotAcceptable(String host) {
        assertFalse(stream.isHostHeaderAcceptable(request(host)));
    }

    @Test
    void requestWithoutHostHeaderIsAcceptable() {
        assertTrue(stream.isHostHeaderAcceptable(
                new StreamRequestMessage(UpnpRequest.Method.GET, URI.create("/description.xml"))));
    }

    private static StreamRequestMessage request(String host) {
        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.GET, URI.create("/description.xml"));
        request.getHeaders().add(UpnpHeader.Type.HOST.getHttpName(), host);
        return request;
    }
}
