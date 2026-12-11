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
package org.jupnp.transport.jakarta.servlet;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.function.Consumer;

import org.jupnp.transport.spi.UpnpStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Collects a request body with the container's non-blocking I/O and passes it on once it is complete. While the
 * client is sending it, the request holds its connection and at most {@link UpnpStream#MAX_REQUEST_BODY_SIZE} bytes,
 * but no thread, and for no longer than the asynchronous request timeout.
 */
final class NonBlockingRequestReader implements ReadListener, AsyncListener {

    private static final Logger LOGGER = LoggerFactory.getLogger(NonBlockingRequestReader.class);

    private final AsyncContext asyncContext;
    private final ServletInputStream inputStream;
    private final Consumer<byte[]> bodyConsumer;
    private final ByteArrayOutputStream body = new ByteArrayOutputStream();
    private final byte[] buffer = new byte[8192];

    // Guarded by this
    private boolean done;

    private NonBlockingRequestReader(AsyncContext asyncContext, ServletInputStream inputStream,
            Consumer<byte[]> bodyConsumer) {
        this.asyncContext = asyncContext;
        this.inputStream = inputStream;
        this.bodyConsumer = bodyConsumer;
    }

    /**
     * Starts reading the body of the request of the given asynchronous context. Must be called before the dispatch
     * that started the asynchronous context returns.
     *
     * @param bodyConsumer gets the body once it is complete. If it is too large, can't be read or isn't complete when
     *            the asynchronous context times out, the request is answered with an error status instead.
     */
    static void start(AsyncContext asyncContext, Consumer<byte[]> bodyConsumer) throws IOException {
        ServletRequest request = asyncContext.getRequest();
        if (request.getContentLengthLong() > UpnpStream.MAX_REQUEST_BODY_SIZE) {
            complete(asyncContext, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
            return;
        }
        NonBlockingRequestReader reader = new NonBlockingRequestReader(asyncContext, request.getInputStream(),
                bodyConsumer);
        asyncContext.addListener(reader);
        reader.inputStream.setReadListener(reader);
    }

    @Override
    public void onDataAvailable() throws IOException {
        if (readAvailableData()) {
            complete(asyncContext, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
        }
    }

    /**
     * @return <code>true</code> if the body turned out to be too large
     */
    private synchronized boolean readAvailableData() throws IOException {
        int read;
        while (!done && inputStream.isReady() && (read = inputStream.read(buffer)) != -1) {
            if (read > UpnpStream.MAX_REQUEST_BODY_SIZE - body.size()) {
                done = true;
                return true;
            }
            body.write(buffer, 0, read);
        }
        return false;
    }

    @Override
    public void onAllDataRead() {
        byte[] requestBody;
        synchronized (this) {
            if (done) {
                return;
            }
            done = true;
            requestBody = body.toByteArray();
        }
        bodyConsumer.accept(requestBody);
    }

    @Override
    public void onError(Throwable t) {
        if (finish()) {
            LOGGER.debug("Reading the request body failed", t);
            complete(asyncContext, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
        }
    }

    @Override
    public void onTimeout(AsyncEvent event) {
        if (finish()) {
            LOGGER.debug("Request body not received in time");
            complete(asyncContext, HttpServletResponse.SC_REQUEST_TIMEOUT);
        }
    }

    @Override
    public void onError(AsyncEvent event) {
        onError(event.getThrowable());
    }

    @Override
    public void onStartAsync(AsyncEvent event) {
    }

    @Override
    public void onComplete(AsyncEvent event) {
    }

    /**
     * @return <code>false</code> if the body has already been passed on or the request answered
     */
    private synchronized boolean finish() {
        if (done) {
            return false;
        }
        done = true;
        return true;
    }

    private static void complete(AsyncContext asyncContext, int status) {
        try {
            HttpServletResponse response = (HttpServletResponse) asyncContext.getResponse();
            if (!response.isCommitted()) {
                response.setStatus(status);
            }
            asyncContext.complete();
        } catch (IllegalStateException e) {
            // E.g. if the container has already completed the request after an error
            LOGGER.debug("Could not complete the request with status {}", status, e);
        }
    }
}
