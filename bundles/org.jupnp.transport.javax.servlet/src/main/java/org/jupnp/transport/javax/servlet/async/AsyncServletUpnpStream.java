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
package org.jupnp.transport.javax.servlet.async;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.servlet.AsyncContext;
import javax.servlet.AsyncEvent;
import javax.servlet.AsyncListener;
import javax.servlet.ServletOutputStream;
import javax.servlet.ServletResponse;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.jupnp.protocol.ProtocolFactory;
import org.jupnp.transport.javax.servlet.ServletUpnpStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Implementation based on Servlet 3.0 API, with non-blocking request body reads (see {@link AsyncServlet}) and
 * response writes when Servlet 3.1 is available.
 * <p>
 * Concrete implementations must provide a connection wrapper, as this wrapper most likely has to access proprietary
 * APIs to implement connection checking.
 * </p>
 *
 * @author Christian Bauer
 */
public abstract class AsyncServletUpnpStream extends ServletUpnpStream implements AsyncListener {

    private final Logger logger = LoggerFactory.getLogger(AsyncServletUpnpStream.class);

    protected final AsyncContext asyncContext;
    protected final HttpServletRequest request;
    private byte[] requestBody;

    // Set as soon as the container has ended the request, it may reuse the request object from then on
    private final AtomicBoolean requestEnded = new AtomicBoolean();
    private boolean completionRequested;

    protected AsyncServletUpnpStream(ProtocolFactory protocolFactory, AsyncContext asyncContext,
            HttpServletRequest request) {
        super(protocolFactory);
        this.asyncContext = asyncContext;
        this.request = request;
        asyncContext.addListener(this);
    }

    @Override
    public void run() {
        if (requestEnded.get()) {
            // This stream has waited for a thread until the container has timed out (or failed) the request. The
            // container has sent its own response and reuses the request object for the next request of the
            // connection, which must not be read and processed as if it was this one.
            logger.debug("Not processing HTTP request, the servlet container has already ended it: {}", this);
            return;
        }
        super.run();
    }

    @Override
    protected HttpServletRequest getRequest() {
        if (requestEnded.get()) {
            throw new IllegalStateException("Asynchronous request has already ended");
        }
        return (HttpServletRequest) asyncContext.getRequest();
    }

    /**
     * Sets the request body that {@link AsyncServlet} has read before it hands this stream to the router.
     */
    void setRequestBody(byte[] requestBody) {
        this.requestBody = requestBody;
    }

    @Override
    protected byte[] getRequestBody() {
        return requestBody;
    }

    @Override
    protected HttpServletResponse getResponse() {
        ServletResponse response;
        if ((response = asyncContext.getResponse()) == null) {
            throw new IllegalStateException("Couldn't get response from asynchronous context, already timed out");
        }
        return (HttpServletResponse) response;
    }

    /**
     * Hands the response body to the container's non-blocking I/O instead of waiting on the calling thread until the
     * client has read it: that thread belongs to an executor the whole UPnP stack shares, and how long the write
     * takes is up to the client.
     */
    @Override
    protected boolean writeResponseBody(byte[] responseBodyBytes) throws IOException {
        if (!AsyncUtil.NON_BLOCKING_WRITE_SUPPORT) {
            return super.writeResponseBody(responseBodyBytes);
        }
        ServletOutputStream outputStream = getResponse().getOutputStream();
        NonBlockingResponseWriter.start(this, outputStream, responseBodyBytes);
        return true;
    }

    // Keep references to Servlet 3.1-only types out of the class loaded on a Servlet 3.0 container.
    private static final class NonBlockingResponseWriter implements WriteListener {
        private final AsyncServletUpnpStream stream;
        private final ServletOutputStream outputStream;
        private final byte[] responseBodyBytes;
        private boolean written;

        static void start(AsyncServletUpnpStream stream, ServletOutputStream outputStream, byte[] responseBodyBytes) {
            outputStream.setWriteListener(new NonBlockingResponseWriter(stream, outputStream, responseBodyBytes));
        }

        NonBlockingResponseWriter(AsyncServletUpnpStream stream, ServletOutputStream outputStream,
                byte[] responseBodyBytes) {
            this.stream = stream;
            this.outputStream = outputStream;
            this.responseBodyBytes = responseBodyBytes;
        }

        @Override
        public void onWritePossible() throws IOException {
            if (!written && outputStream.isReady()) {
                written = true;
                outputStream.write(responseBodyBytes);
            }
            // The container calls back once it becomes ready again if it is still writing.
            if (written && outputStream.isReady()) {
                stream.complete();
            }
        }

        @Override
        public void onError(Throwable t) {
            stream.logger.info("Exception occurred while writing the response body", t);
            try {
                stream.responseException(t);
            } finally {
                stream.complete();
            }
        }
    }

    @Override
    protected synchronized void complete() {
        if (completionRequested) {
            return;
        }
        completionRequested = true;
        try {
            asyncContext.complete();
        } catch (IllegalStateException e) {
            completionRequested = false;
            // If Jetty's connection, for whatever reason, is in an illegal state, this will be thrown
            // and we can "probably" ignore it. The request is complete, no matter how it ended.
            logger.info("Error calling servlet container's AsyncContext#complete() method", e);
        }
    }

    @Override
    public void onStartAsync(AsyncEvent event) throws IOException {
        // This is a completely useless callback, it will only be called on request.startAsync() which
        // then immediately removes the listener... what were they thinking.
    }

    @Override
    public void onComplete(AsyncEvent event) throws IOException {
        logger.trace("Completed asynchronous processing of HTTP request: {}", event.getSuppliedRequest());
        if (requestEnded.compareAndSet(false, true)) {
            responseSent(responseMessage);
        }
    }

    @Override
    public void onTimeout(AsyncEvent event) throws IOException {
        logger.trace("Asynchronous processing of HTTP request timed out: {}", event.getSuppliedRequest());
        finishFailedRequest(new IOException("Asynchronous request timed out"),
                HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }

    @Override
    public void onError(AsyncEvent event) throws IOException {
        logger.trace("Asynchronous processing of HTTP request error", event.getThrowable());
        finishFailedRequest(event.getThrowable(), HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }

    @Override
    public void rejected(Throwable failure) {
        finishFailedRequest(failure, HttpServletResponse.SC_SERVICE_UNAVAILABLE);
    }

    @Override
    protected void responseException(Throwable failure) {
        if (requestEnded.compareAndSet(false, true)) {
            super.responseException(failure);
        }
    }

    private void finishFailedRequest(Throwable failure, int status) {
        try {
            responseException(failure);
            HttpServletResponse response = getResponse();
            if (!response.isCommitted()) {
                response.setStatus(status);
            }
        } catch (IllegalStateException e) {
            logger.debug("The container already completed the asynchronous request", e);
        } finally {
            complete();
        }
    }

    @Override
    public String toString() {
        return "" + hashCode();
    }
}
