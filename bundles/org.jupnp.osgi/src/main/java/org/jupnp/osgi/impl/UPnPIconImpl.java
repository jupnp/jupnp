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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.URISyntaxException;

import org.jupnp.UpnpService;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.meta.Device;
import org.jupnp.model.meta.Icon;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.osgi.util.OSGiContext;
import org.jupnp.transport.Router;
import org.jupnp.transport.RouterException;
import org.osgi.service.upnp.UPnPIcon;

/**
 * @author Bruce Green
 */
public class UPnPIconImpl implements UPnPIcon {

    private final Icon icon;

    public UPnPIconImpl(Icon icon) {
        this.icon = icon;
    }

    @Override
    public String getMimeType() {
        return icon.getMimeType().toString();
    }

    @Override
    public int getWidth() {
        return icon.getWidth();
    }

    @Override
    public int getHeight() {
        return icon.getHeight();
    }

    @Override
    public int getSize() {
        return -1;
    }

    @Override
    public int getDepth() {
        return icon.getDepth();
    }

    /**
     * Loads the icon of a remote device completely, with the {@link org.jupnp.transport.spi.StreamClient} of jUPnP. It
     * limits the time and the size, and doesn't follow redirects.
     * <p>
     * The icon is only loaded from the IP address of the device descriptor, see
     * {@link RemoteDevice#normalizeServiceURI(java.net.URI)}: the device must not make us send requests to a host of
     * its choosing.
     * </p>
     */
    @Override
    public InputStream getInputStream() throws IOException {
        Device device = icon.getDevice();
        if (!(device instanceof RemoteDevice)) {
            return null;
        }

        URI uri;
        try {
            uri = ((RemoteDevice) device).normalizeServiceURI(icon.getUri()).toURI();
        } catch (IllegalArgumentException | URISyntaxException e) {
            throw new IOException("The icon of a remote device has no acceptable URL", e);
        }

        UpnpService upnpService = OSGiContext.getUpnpService();
        Router router = upnpService == null ? null : upnpService.getRouter();
        if (router == null) {
            throw new IOException("Can't load the icon of a remote device, jUPnP is not running");
        }

        StreamResponseMessage response;
        try {
            response = router.send(new StreamRequestMessage(UpnpRequest.Method.GET, uri));
        } catch (RouterException e) {
            if (e.getCause() instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Interrupted while loading the icon of a remote device");
            }
            throw new IOException("Loading the icon of a remote device failed", e);
        }

        if (response == null) {
            throw new IOException("Loading the icon of a remote device failed, took too long or the icon is too large");
        }
        if (response.getOperation().isFailed()) {
            throw new IOException("Loading the icon of a remote device failed, response status: "
                    + response.getOperation().getStatusCode());
        }
        ContentTypeHeader contentType = response.getContentTypeHeader();
        if (contentType != null && contentType.isText()) {
            throw new IOException("The remote device responded with a text instead of an icon");
        }
        byte[] image = response.getBodyBytes();
        return new ByteArrayInputStream(image == null ? new byte[0] : image);
    }
}
