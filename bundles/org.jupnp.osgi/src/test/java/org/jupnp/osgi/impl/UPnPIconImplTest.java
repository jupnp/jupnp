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
package org.jupnp.osgi.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.Icon;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDN;
import org.jupnp.osgi.util.OSGiContext;
import org.jupnp.transport.RouterException;

class UPnPIconImplTest {

    private final List<String> requests = new ArrayList<>();
    private final byte[] image = new byte[10_000];

    private MockUpnpService upnpService;
    private OSGiContext context;
    private StreamResponseMessage response;
    private RouterException failure;

    @BeforeEach
    void setUp() {
        new Random(1).nextBytes(image);
        response = createResponse(200, "image/png");
        upnpService = new MockUpnpService() {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public StreamResponseMessage send(StreamRequestMessage msg) throws RouterException {
                        requests.add(msg.getOperation().getHttpMethodName() + " " + msg.getUri());
                        if (failure != null) {
                            throw failure;
                        }
                        return response;
                    }
                };
            }
        };
        upnpService.startup();
        context = new OSGiContext(null, upnpService);
    }

    @AfterEach
    void tearDown() {
        context.deactivate();
        upnpService.shutdown();
    }

    @ParameterizedTest
    @ValueSource(strings = { "/icon", "icon", "http://192.0.2.1:8080/icon" })
    void loadsIcon(String iconUri) throws Exception {
        try (InputStream in = createIcon(iconUri, null).getInputStream()) {
            assertArrayEquals(image, in.readAllBytes());
        }
        assertEquals(List.of("GET http://192.0.2.1:8080/icon"), requests);
    }

    @Test
    void loadsIconWithoutContentType() throws Exception {
        response = createResponse(200, null);
        try (InputStream in = createIcon("/icon", null).getInputStream()) {
            assertArrayEquals(image, in.readAllBytes());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "http://192.0.2.2:8080/icon", "http://localhost:8080/icon", "//device.invalid/icon",
            "https://device.invalid/icon" })
    void doesNotLoadIconFromOtherHost(String iconUri) throws Exception {
        assertNotRequested(createIcon(iconUri, null));
    }

    @Test
    void doesNotLoadIconFromOtherHostOfBaseURL() throws Exception {
        assertNotRequested(createIcon("/icon", "http://192.0.2.2:8080/"));
    }

    @ParameterizedTest
    @ValueSource(ints = { 301, 302, 303, 307, 308, 404, 500 })
    void doesNotReturnBodyOfOtherStatus(int status) throws Exception {
        response = createResponse(status, "image/png");
        assertNotLoaded();
    }

    @ParameterizedTest
    @ValueSource(strings = { "text/html", "Text/html", "TEXT/HTML", "TEXT/XML", "image/svg+xml", "IMAGE/SVG+XML",
            "application/xhtml+xml", "application/xml" })
    void doesNotReturnNonIconContentType(String contentType) throws Exception {
        response = createResponse(200, contentType);
        assertNotLoaded();
    }

    @Test
    void doesNotReturnResponseWithAdditionalNonIconContentType() throws Exception {
        response = createResponse(200, "image/png");
        response.getHeaders().add("Content-Type", "text/html");
        assertNotLoaded();
    }

    @ParameterizedTest
    @ValueSource(strings = { "text/html", "Text/html", "image/svg+xml", "application/xhtml+xml", "image/*",
            "image/png,", "image/p ng", "\u0130mage/png", "\u0131mage/png" })
    void doesNotLoadIconWithUnsupportedDeclaredMimeType(String declaredMimeType) throws Exception {
        UPnPIconImpl icon = createIcon("/icon", null, declaredMimeType);
        assertEquals("application/octet-stream", icon.getMimeType());
        assertNotRequested(icon);
    }

    @Test
    void loadsIconWithMissingDeclaredMimeType() throws Exception {
        UPnPIconImpl icon = createIcon("/icon", null, null);
        assertEquals("application/octet-stream", icon.getMimeType());
        try (InputStream in = icon.getInputStream()) {
            assertArrayEquals(image, in.readAllBytes());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "IMAGE/PNG", "image/png; charset=\"utf-8\"", "application/octet-stream", "", "jpg" })
    void loadsIconWithCompatibleOrIgnoredResponseContentType(String contentType) throws Exception {
        response = createResponse(200, contentType);
        UPnPIconImpl icon = createIcon("/icon", null, "IMAGE/PNG; charset=\"utf-8\"");
        assertEquals("image/png", icon.getMimeType());
        try (InputStream in = icon.getInputStream()) {
            assertArrayEquals(image, in.readAllBytes());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "image/png;x=\"\\\", text/html;y=\\\"\"", "image/png;x=\"a\r\nb\"",
            "image/png;a, text/html" })
    void doesNotReturnParametersOfDeclaredMimeType(String declaredMimeType) throws Exception {
        assertEquals("image/png", createIcon("/icon", null, declaredMimeType).getMimeType());
    }

    @Test
    void returnsNullInputStreamForLocalDeviceIcon() throws Exception {
        Icon localIcon = new Icon("image/png", 48, 48, 24, "icon.png", image);
        assertNull(new UPnPIconImpl(localIcon).getInputStream());
    }

    /**
     * The device doesn't answer, sends too much, or needs too long.
     */
    @Test
    void failsWithoutResponse() throws Exception {
        response = null;
        assertNotLoaded();
    }

    @Test
    void failsWithRouter() throws Exception {
        failure = new RouterException("Router is busy");
        assertNotLoaded();
    }

    @Test
    void keepsInterruption() throws Exception {
        failure = new RouterException("Interrupted", new InterruptedException());
        UPnPIconImpl icon = createIcon("/icon", null);
        assertThrows(InterruptedIOException.class, icon::getInputStream);
        assertTrue(Thread.interrupted());
    }

    @Test
    void failsAfterDeactivation() throws Exception {
        context.deactivate();
        assertNotRequested(createIcon("/icon", null));
    }

    private void assertNotLoaded() throws Exception {
        UPnPIconImpl icon = createIcon("/icon", null);
        assertThrows(IOException.class, icon::getInputStream);
        assertEquals(1, requests.size());
    }

    private void assertNotRequested(UPnPIconImpl icon) {
        assertThrows(IOException.class, icon::getInputStream);
        assertEquals(List.of(), requests);
    }

    /**
     * Same as the stream clients create it from the received response.
     */
    private StreamResponseMessage createResponse(int status, String contentType) {
        StreamResponseMessage message = new StreamResponseMessage(new UpnpResponse(status, "Status"));
        if (contentType != null) {
            message.getHeaders().add("Content-Type", contentType);
        }
        message.setBodyCharacters(image);
        return message;
    }

    private static UPnPIconImpl createIcon(String iconUri, String baseUrl) throws Exception {
        return createIcon(iconUri, baseUrl, "image/png");
    }

    private static UPnPIconImpl createIcon(String iconUri, String baseUrl, String mimeType) throws Exception {
        Icon icon = new Icon(mimeType, 48, 48, 24, URI.create(iconUri));
        URL base = baseUrl != null ? new URL(baseUrl) : null;
        new RemoteDevice(
                new RemoteDeviceIdentity(new UDN("test"), 1800, new URL("http://192.0.2.1:8080/device.xml"), null,
                        InetAddress.getLoopbackAddress()),
                new UDADeviceType("BinaryLight"), new DeviceDetails(base, "Lamp", null, null, null, null, null), icon,
                (RemoteService[]) null);
        return new UPnPIconImpl(icon);
    }
}
