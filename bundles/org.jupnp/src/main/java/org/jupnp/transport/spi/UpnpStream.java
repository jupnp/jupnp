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

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jupnp.model.ModelUtil;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.protocol.ProtocolCreationException;
import org.jupnp.protocol.ProtocolFactory;
import org.jupnp.protocol.ReceivingSync;
import org.jupnp.util.URIUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A runnable representation of a single HTTP request/response procedure.
 * <p>
 * Instantiated by the {@link StreamServer}, executed by the
 * {@link org.jupnp.transport.Router}. See the pseudo-code example
 * in the documentation of {@link StreamServer}. An implementation's
 * <code>run()</code> method has to call the {@link #process(org.jupnp.model.message.StreamRequestMessage)},
 * {@link #responseSent(org.jupnp.model.message.StreamResponseMessage)} and
 * {@link #responseException(Throwable)} methods.
 * </p>
 * <p>
 * An implementation does not have to be thread-safe.
 * </p>
 * 
 * @author Christian Bauer
 */
public abstract class UpnpStream implements Runnable {

    private final Logger logger = LoggerFactory.getLogger(UpnpStream.class);

    /**
     * The maximum size in bytes of a request body an implementation should accept from a client.
     * <p>
     * UPnP request bodies are SOAP envelopes and GENA property sets, which are small. Any client on the network can
     * send a request to the stream server, so implementations must not buffer request bodies without a bound, or
     * a single request can exhaust the heap.
     * </p>
     */
    public static final int MAX_REQUEST_BODY_SIZE = 4 * 1024 * 1024;

    /**
     * A host, either a bracketed IPv6 literal or without colon, and an optional port.
     */
    private static final Pattern HOST_HEADER = Pattern.compile("(\\[[^\\]]+\\]|[^:\\[\\]]+)(:\\d{1,5})?");

    protected final ProtocolFactory protocolFactory;
    protected ReceivingSync syncProtocol;

    protected UpnpStream(ProtocolFactory protocolFactory) {
        this.protocolFactory = protocolFactory;
    }

    public ProtocolFactory getProtocolFactory() {
        return protocolFactory;
    }

    /**
     * Selects a UPnP protocol, runs it within the calling thread, returns the response.
     * <p>
     * This method will return <code>null</code> if the UPnP protocol returned <code>null</code>.
     * The HTTP response in this case is always <em>404 NOT FOUND</em>. Any other (HTTP) error
     * condition will be encapsulated in the returned response message and has to be
     * passed to the HTTP client as it is.
     * </p>
     * 
     * @param requestMsg The TCP (HTTP) stream request message.
     * @return The TCP (HTTP) stream response message, or <code>null</code> if a 404 should be send to the client.
     */
    public StreamResponseMessage process(StreamRequestMessage requestMsg) {
        logger.trace("Processing stream request message: {}", requestMsg);

        if (!isHostHeaderAcceptable(requestMsg)) {
            logger.warn("Rejecting stream request, HOST header is not an IP address: {}",
                    ModelUtil.toLogString(requestMsg.getHeaders().getFirstHeader(UpnpHeader.Type.HOST.getHttpName())));
            return new StreamResponseMessage(UpnpResponse.Status.BAD_REQUEST);
        }

        try {
            // Try to get a protocol implementation that matches the request message
            syncProtocol = getProtocolFactory().createReceivingSync(requestMsg);
        } catch (ProtocolCreationException e) {
            logger.warn("Processing stream request failed", e);
            return new StreamResponseMessage(UpnpResponse.Status.NOT_IMPLEMENTED);
        }

        // Run it
        logger.trace("Running protocol for synchronous message processing: {}", syncProtocol);
        syncProtocol.run();

        // ... then grab the response
        StreamResponseMessage responseMsg = syncProtocol.getOutputMessage();

        if (responseMsg == null) {
            // That's ok, the caller is supposed to handle this properly (e.g. convert it to HTTP 404)
            logger.trace("Protocol did not return any response message");
            return null;
        }
        logger.trace("Protocol returned response: {}", responseMsg);
        return responseMsg;
    }

    /**
     * Checks that the request was addressed to this host and not to some other site.
     * <p>
     * Every URL jUPnP advertises is built from an interface address (see {@link org.jupnp.model.Location}),
     * so UPnP peers always send an IP literal in the <code>HOST</code> header. A host name means the
     * client was talking to some other site, e.g. a browser whose page was loaded from a name that has
     * since been re-pointed at this host (DNS rebinding); such a request must not be served.
     * </p>
     * <p>
     * A missing <code>HOST</code> header (HTTP/1.0) is left to the protocol implementations.
     * </p>
     *
     * @param requestMsg The TCP (HTTP) stream request message.
     * @return <code>true</code> if the request has no <code>HOST</code> header or if its value is an IP literal
     *         (see {@link URIUtil#parseIPLiteral(String)}) or <code>localhost</code>, each with an optional port.
     */
    protected boolean isHostHeaderAcceptable(StreamRequestMessage requestMsg) {
        String host = requestMsg.getHeaders().getFirstHeader(UpnpHeader.Type.HOST.getHttpName());
        if (host == null) {
            return true;
        }
        Matcher matcher = HOST_HEADER.matcher(host.trim());
        return matcher.matches()
                && ("localhost".equalsIgnoreCase(matcher.group(1)) || URIUtil.parseIPLiteral(matcher.group(1)) != null);
    }

    /**
     * Must be called by a subclass after the response has been successfully sent to the client.
     *
     * @param responseMessage The response message successfully sent to the client.
     */
    protected void responseSent(StreamResponseMessage responseMessage) {
        if (syncProtocol != null) {
            try {
                syncProtocol.responseSent(responseMessage);
            } catch (RuntimeException e) {
                // Some transports call this from a callback of their container, which only logs an exception. Tell
                // the protocol, so it can undo what it has prepared for a response which counts as delivered.
                logger.warn("Protocol failed after its response was sent: {}", syncProtocol, e);
                syncProtocol.responseException(e);
            }
        }
    }

    /**
     * Must be called by a subclass if the response was not delivered to the client.
     *
     * @param t The reason why the response wasn't delivered.
     */
    protected void responseException(Throwable t) {
        if (syncProtocol != null) {
            syncProtocol.responseException(t);
        }
    }

    /**
     * Called when the router or its executor cannot start this stream. Transports can override it to complete the
     * exchange immediately.
     *
     * @param failure the reason the stream was rejected
     */
    public void rejected(Throwable failure) {
        responseException(failure);
    }

    @Override
    public String toString() {
        return "(" + getClass().getSimpleName() + ")";
    }
}
