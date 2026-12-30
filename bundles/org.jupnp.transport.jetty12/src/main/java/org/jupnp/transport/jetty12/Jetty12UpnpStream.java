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
package org.jupnp.transport.jetty12;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jetty.http.DateGenerator;
import org.eclipse.jetty.http.HttpField;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;
import org.jupnp.model.ModelUtil;
import org.jupnp.model.message.Connection;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpHeaders;
import org.jupnp.model.message.UpnpMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.protocol.ProtocolFactory;
import org.jupnp.transport.spi.UpnpStream;
import org.jupnp.util.io.IO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link UpnpStream} implementation based on the Jetty 12.x core API.
 *
 * @author Holger Friedrich - initial contribution
 */
public class Jetty12UpnpStream extends UpnpStream {

    private final Logger logger = LoggerFactory.getLogger(Jetty12UpnpStream.class);

    protected final Request request;
    protected final Response response;
    protected final Callback callback;
    private final byte[] requestBody;
    private boolean responsePending;

    // Either run() or rejected() claims the exchange and completes the callback.
    private final AtomicBoolean started = new AtomicBoolean();

    protected Jetty12UpnpStream(ProtocolFactory protocolFactory, Request request, Response response,
            Callback callback) {
        this(protocolFactory, request, response, callback, null);
    }

    /**
     * @param requestBody the request body if it has already been read, otherwise <code>null</code> to read it from
     *            the request when this stream runs
     */
    Jetty12UpnpStream(ProtocolFactory protocolFactory, Request request, Response response, Callback callback,
            byte[] requestBody) {
        super(protocolFactory);
        this.request = request;
        this.response = response;
        this.callback = callback;
        this.requestBody = requestBody;
    }

    @Override
    public void run() {
        if (!started.compareAndSet(false, true)) {
            logger.debug("Exchange has already been failed, not processing stream: {}", this);
            return;
        }

        try {
            StreamRequestMessage requestMessage = readRequestMessage();
            logger.trace("Processing new request message: {}", requestMessage);

            StreamResponseMessage responseMessage = process(requestMessage);

            if (responseMessage != null) {
                logger.trace("Preparing HTTP response message: {}", responseMessage);
                writeResponseMessage(responseMessage);
                if (responsePending) {
                    return;
                }
            } else {
                // If it's null, it's 404
                logger.trace("Sending HTTP response status: {}", HttpURLConnection.HTTP_NOT_FOUND);
                response.setStatus(HttpURLConnection.HTTP_NOT_FOUND);
            }

            callback.succeeded();
            responseSent(responseMessage);
        } catch (Throwable t) {
            // Nothing else completes a started exchange, not even an idle timeout, so complete it for an Error as well.
            // Complete it first, so that Jetty releases the connection even if logging fails. Jetty ignores this if
            // the callback has already succeeded.
            callback.failed(t);
            logger.info("Exception occurred during UPnP stream processing", t);
            responseException(t);
            if (t instanceof Error error) {
                throw error;
            }
        }
    }

    /**
     * Fails the exchange if this stream has not been run yet, because the router dropped it or because it is still
     * waiting for a thread. A stream that is running completes the exchange itself.
     *
     * @param failure The failure of the request as reported by Jetty, e.g. the idle timeout of its connection.
     */
    @Override
    public void rejected(Throwable failure) {
        if (started.compareAndSet(false, true)) {
            logger.debug("Stream {} has not been run, failing exchange: {}", this, failure.toString());
            callback.failed(failure);
        }
    }

    protected StreamRequestMessage readRequestMessage() throws IOException {
        // Extract what we need from the HTTP request
        String requestMethod = request.getMethod();
        String requestURI = request.getHttpURI().getPathQuery();

        logger.trace("Processing HTTP request: {} {} ", requestMethod, requestURI);

        StreamRequestMessage requestMessage;
        try {
            requestMessage = new StreamRequestMessage(UpnpRequest.Method.getByHttpName(requestMethod),
                    URI.create(requestURI));
        } catch (IllegalArgumentException e) {
            // Without the cause: its message contains the received text, which must not add lines to the log
            throw new RuntimeException("Invalid request URI: " + ModelUtil.toLogString(e.getMessage()));
        }

        if (requestMessage.getOperation().getMethod().equals(UpnpRequest.Method.UNKNOWN)) {
            throw new RuntimeException("Method not supported: " + ModelUtil.toLogString(requestMethod));
        }

        // Connection wrapper
        requestMessage.setConnection(createConnection());

        // Headers
        UpnpHeaders headers = new UpnpHeaders();
        for (HttpField field : request.getHeaders()) {
            headers.add(field.getName(), field.getValue());
        }
        requestMessage.setHeaders(headers);

        // Body
        byte[] bodyBytes;
        if (requestBody != null) {
            // Collected by Jetty12ServerContainer's handler before it handed the request to the router
            bodyBytes = requestBody;
        } else if (UpnpRequest.Method.GET.getHttpName().equals(requestMethod)) {
            // No body expected for a GET request
            bodyBytes = new byte[0];
        } else {
            try (InputStream is = Request.asInputStream(request)) {
                bodyBytes = IO.readAllBytes(is, MAX_REQUEST_BODY_SIZE);
            }
        }
        logger.trace("Reading request body bytes: {}", bodyBytes.length);

        if (bodyBytes.length > 0 && requestMessage.isContentTypeMissingOrText()) {
            logger.trace("Request contains textual entity body, converting then setting string on message");
            requestMessage.setBodyCharacters(bodyBytes);
        } else if (bodyBytes.length > 0) {
            logger.trace("Request contains binary entity body, setting bytes on message");
            requestMessage.setBody(UpnpMessage.BodyType.BYTES, bodyBytes);
        } else {
            logger.trace("Request did not contain entity body");
        }

        return requestMessage;
    }

    protected void writeResponseMessage(StreamResponseMessage responseMessage) throws Exception {
        logger.trace("Sending HTTP response status: {}", responseMessage.getOperation().getStatusCode());

        response.setStatus(responseMessage.getOperation().getStatusCode());

        // Headers
        for (Map.Entry<String, List<String>> entry : responseMessage.getHeaders().entrySet()) {
            for (String value : entry.getValue()) {
                response.getHeaders().add(entry.getKey(), value);
            }
        }
        // The Date header is recommended in UDA
        response.getHeaders().put(HttpHeader.DATE, DateGenerator.formatDate(System.currentTimeMillis()));

        // Body
        byte[] responseBodyBytes = responseMessage.hasBody() ? responseMessage.getBodyBytes() : null;

        if (responseBodyBytes != null && responseBodyBytes.length > 0) {
            logger.trace("Response message has body, writing bytes to stream...");
            // Don't wait on the calling thread until the client has read the body: that thread belongs to an
            // executor the whole UPnP stack shares, and how long the write takes is up to the client.
            response.write(true, ByteBuffer.wrap(responseBodyBytes), new Callback() {
                @Override
                public void succeeded() {
                    callback.succeeded();
                    responseSent(responseMessage);
                }

                @Override
                public void failed(Throwable t) {
                    logger.info("Exception occurred while writing the response body", t);
                    responseException(t);
                    callback.failed(t);
                }
            });
            responsePending = true;
        }
    }

    protected Connection createConnection() {
        return new Jetty12ServerConnection(request);
    }

    /**
     * UPnP {@link Connection} implementation backed by a Jetty 12.x server {@link Request}.
     */
    protected static class Jetty12ServerConnection implements Connection {

        protected final Request request;

        public Jetty12ServerConnection(Request request) {
            this.request = request;
        }

        @Override
        public boolean isOpen() {
            return request.getConnectionMetaData().getConnection().getEndPoint().isOpen();
        }

        @Override
        public InetAddress getRemoteAddress() {
            return getInetAddress(request.getConnectionMetaData().getRemoteSocketAddress());
        }

        @Override
        public InetAddress getLocalAddress() {
            return getInetAddress(request.getConnectionMetaData().getLocalSocketAddress());
        }

        private InetAddress getInetAddress(SocketAddress socketAddress) {
            if (socketAddress instanceof InetSocketAddress inetSocketAddress) {
                return inetSocketAddress.getAddress();
            }
            return null;
        }
    }

    @Override
    public String toString() {
        return "" + hashCode();
    }
}
