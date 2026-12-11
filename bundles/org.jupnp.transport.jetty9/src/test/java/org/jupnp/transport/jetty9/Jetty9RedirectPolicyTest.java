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
package org.jupnp.transport.jetty9;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.net.URI;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.UpnpRequest;

class Jetty9RedirectPolicyTest {

    @ParameterizedTest
    @EnumSource(value = UpnpRequest.Method.class, names = { "GET", "POST", "SUBSCRIBE", "UNSUBSCRIBE", "NOTIFY" })
    void requestUsesConfiguredRedirectPolicy(UpnpRequest.Method method) throws Exception {
        Jetty9StreamClientImpl client = new Jetty9StreamClientImpl(new Jetty9StreamClientConfigurationImpl(null));
        try {
            StreamRequestMessage request = new StreamRequestMessage(method, URI.create("http://localhost/service"));
            request.setBody("<request/>");
            assertFalse(client.createRequest(request).isFollowRedirects());
        } finally {
            client.stop();
        }
    }
}
