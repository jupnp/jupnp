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
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.jupnp.UpnpService;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.Device;
import org.jupnp.model.meta.Icon;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.osgi.util.OSGiContext;
import org.jupnp.transport.Router;
import org.jupnp.transport.RouterException;
import org.jupnp.util.MimeType;
import org.osgi.service.upnp.UPnPIcon;

/**
 * @author Bruce Green
 */
public class UPnPIconImpl implements UPnPIcon {

    private static final String UNKNOWN_MIME_TYPE = "application/octet-stream";

    /**
     * The characters that RFC 6838 allows in the name of a subtype.
     */
    private static final Pattern SUBTYPE = Pattern.compile("[a-z0-9][a-z0-9!#$&^_.+-]*");

    private final Icon icon;

    public UPnPIconImpl(Icon icon) {
        this.icon = icon;
    }

    /**
     * @return The declared media type in lower case and without parameters. If it is missing or not supported, this is
     *         <code>application/octet-stream</code> and not <code>null</code>: without a type the receiver of the icon
     *         would have to guess it from the content.
     */
    @Override
    public String getMimeType() {
        MimeType mimeType = icon.getMimeType();
        return isSupportedIconMimeType(mimeType) ? mimeType.toStringNoParameters().toLowerCase(Locale.ROOT)
                : UNKNOWN_MIME_TYPE;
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

        MimeType declaredMimeType = icon.getMimeType();
        if (declaredMimeType != null && !isSupportedIconMimeType(declaredMimeType)) {
            throw new IOException("The icon of a remote device has no acceptable media type");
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
        List<UpnpHeader> contentTypes = response.getHeaders().get(UpnpHeader.Type.CONTENT_TYPE);
        if (contentTypes != null) {
            for (UpnpHeader header : contentTypes) {
                if (header instanceof ContentTypeHeader
                        && !isSupportedResponseMimeType(((ContentTypeHeader) header).getValue())) {
                    throw new IOException("The remote device responded with an unacceptable content type for an icon");
                }
            }
        }
        byte[] image = response.getBodyBytes();
        return new ByteArrayInputStream(image == null ? new byte[0] : image);
    }

    private static boolean isSupportedResponseMimeType(MimeType mimeType) {
        return mimeType == null || isSupportedIconMimeType(mimeType)
                || UNKNOWN_MIME_TYPE.equalsIgnoreCase(mimeType.toStringNoParameters());
    }

    private static boolean isSupportedIconMimeType(MimeType mimeType) {
        if (mimeType == null || !"image".equals(mimeType.getType().toLowerCase(Locale.ROOT))) {
            return false;
        }
        String subtype = mimeType.getSubtype().toLowerCase(Locale.ROOT);
        return SUBTYPE.matcher(subtype).matches() && !"svg".equals(subtype) && !subtype.endsWith("+xml");
    }
}
