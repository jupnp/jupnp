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

import static org.eclipse.jetty.http.HttpHeader.CONNECTION;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectableChannel;
import java.nio.channels.SelectionKey;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.HttpDestination;
import org.eclipse.jetty.client.api.Connection;
import org.eclipse.jetty.client.api.ContentProvider;
import org.eclipse.jetty.client.api.ContentResponse;
import org.eclipse.jetty.client.api.Request;
import org.eclipse.jetty.client.http.HttpChannelOverHTTP;
import org.eclipse.jetty.client.http.HttpClientTransportOverHTTP;
import org.eclipse.jetty.client.http.HttpConnectionOverHTTP;
import org.eclipse.jetty.client.http.HttpReceiverOverHTTP;
import org.eclipse.jetty.client.util.BytesContentProvider;
import org.eclipse.jetty.client.util.StringContentProvider;
import org.eclipse.jetty.http.BadMessageException;
import org.eclipse.jetty.http.HttpFields;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.io.EndPoint;
import org.eclipse.jetty.io.ManagedSelector;
import org.eclipse.jetty.io.SelectorManager;
import org.eclipse.jetty.io.SocketChannelEndPoint;
import org.eclipse.jetty.util.Promise;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.eclipse.jetty.util.thread.Scheduler;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpHeaders;
import org.jupnp.model.message.UpnpMessage;
import org.jupnp.model.message.UpnpOperation;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.transport.spi.AbstractStreamClient;
import org.jupnp.transport.spi.InitializationException;
import org.jupnp.transport.spi.StreamClient;
import org.jupnp.util.SpecificationViolationReporter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Implementation based on <a href="http://www.eclipse.org/jetty/">Jetty 9.2.x</a>.
 * <p>
 *
 * @author Victor Toni - initial contribution
 */
public class Jetty9StreamClientImpl extends AbstractStreamClient<Jetty9StreamClientConfigurationImpl, Request> {

    /**
     * Upper limit for response metadata: the status line with the headers, the bytes between two parts of the body
     * such as chunk framing, and the trailers.
     */
    private static final int MAX_RESPONSE_HEADERS_SIZE = 64 * 1024;
    private static final int MAX_RESPONSE_READ_AHEAD = 16 * 1024;

    private final Logger logger = LoggerFactory.getLogger(StreamClient.class);

    protected final Jetty9StreamClientConfigurationImpl configuration;
    protected final HttpClient httpClient;
    protected final HttpFields defaultHttpFields = new HttpFields();

    public Jetty9StreamClientImpl(Jetty9StreamClientConfigurationImpl configuration) throws InitializationException {
        this.configuration = configuration;

        // Request#send limits the response body. The transport also limits everything outside that body.
        httpClient = new HttpClient(new LimitedResponseHeadersTransport(), null);
        // Every request must stay at the destination checked by the UPnP protocol.
        httpClient.setFollowRedirects(false);

        // These are some safety settings, we should never run into these timeouts as we
        // do our own expiration checking
        httpClient.setConnectTimeout((getConfiguration().getTimeoutSeconds() + 5) * 1000);
        httpClient.setMaxConnectionsPerDestination(2);
        // A response may take as long as the request timeout, an idle connection must not be closed before that
        httpClient
                .setIdleTimeout(TimeUnit.SECONDS.toMillis(Math.max(60L, getConfiguration().getTimeoutSeconds() + 5L)));
        // Exists in all Jetty 9.4 releases, unlike setDestinationIdleTimeout(long) to which newer releases delegate
        // with a timeout of 10 seconds. Older releases remove a destination when its last connection is closed.
        httpClient.setRemoveIdleDestinations(true);

        int cpus = Runtime.getRuntime().availableProcessors();
        int maxThreads = 5 * cpus;

        final QueuedThreadPool queuedThreadPool = createThreadPool("jupnp-jetty-client", 5, maxThreads, 60000);

        httpClient.setExecutor(queuedThreadPool);

        int socketBufferSize = getConfiguration().getSocketBufferSize();
        if (socketBufferSize != -1) {
            httpClient.setRequestBufferSize(socketBufferSize);
        }
        int responseBufferSize = socketBufferSize == -1 ? httpClient.getResponseBufferSize() : socketBufferSize;
        httpClient.setResponseBufferSize(Math.min(responseBufferSize, MAX_RESPONSE_READ_AHEAD));

        try {
            httpClient.setCookieStore(new org.eclipse.jetty.util.HttpCookieStore.Empty());
            httpClient.start();
        } catch (final Exception e) {
            logger.error("Failed to instantiate HTTP client", e);
            throw new InitializationException("Failed to instantiate HTTP client", e);
        }

        // Don't offer or decode compressed responses (the client registers a gzip decoder when it starts).
        // Responses are buffered up to a maximum size, which has to limit the bytes a device sends and not
        // what a few of them expand to.
        httpClient.getContentDecoderFactories().clear();
    }

    @Override
    public Jetty9StreamClientConfigurationImpl getConfiguration() {
        return configuration;
    }

    @Override
    protected Request createRequest(StreamRequestMessage requestMessage) {
        final UpnpRequest upnpRequest = requestMessage.getOperation();

        logger.trace("Creating HTTP request. URI: '{}' method: '{}'", upnpRequest.getURI(), upnpRequest.getMethod());
        Request request;
        switch (upnpRequest.getMethod()) {
            case GET:
            case SUBSCRIBE:
            case UNSUBSCRIBE:
            case POST:
            case NOTIFY:
                try {
                    request = httpClient.newRequest(upnpRequest.getURI()).method(upnpRequest.getHttpMethodName());
                } catch (IllegalArgumentException e) {
                    logger.debug("Cannot create request because URI '{}' is invalid", upnpRequest.getURI(), e);
                    return null;
                }
                break;
            default:
                throw new RuntimeException("Unknown HTTP method: " + upnpRequest.getHttpMethodName());
        }
        switch (upnpRequest.getMethod()) {
            case POST:
            case NOTIFY:
                request.content(createContentProvider(requestMessage));
                break;
            default:
        }

        // prepare default headers
        request.getHeaders().add(defaultHttpFields);

        // FIXME: what about HTTP2 ?
        if (requestMessage.getOperation().getHttpMinorVersion() == 0) {
            request.version(HttpVersion.HTTP_1_0);
        } else {
            request.version(HttpVersion.HTTP_1_1);
            // This closes the http connection immediately after the call.
            //
            // Even though jetty client is able to close connections properly,
            // it still takes ~30 seconds to do so. This may cause too many
            // connections for installations with many upnp devices.
            request.header(CONNECTION, "close");
        }

        // Add the default user agent if not already set on the message
        if (!requestMessage.getHeaders().containsKey(UpnpHeader.Type.USER_AGENT)) {
            request.agent(getConfiguration().getUserAgentValue(requestMessage.getUdaMajorVersion(),
                    requestMessage.getUdaMinorVersion()));
        }

        // Headers
        HeaderUtil.add(request, requestMessage.getHeaders());

        return request;
    }

    @Override
    protected Callable<StreamResponseMessage> createCallable(final StreamRequestMessage requestMessage,
            final Request request) {
        return () -> {
            logger.trace("Sending HTTP request: {}", requestMessage);
            try {
                final ContentResponse httpResponse = request.send();

                logger.trace("Received HTTP response: {}", httpResponse.getReason());

                // Status
                final UpnpResponse responseOperation = new UpnpResponse(httpResponse.getStatus(),
                        httpResponse.getReason());

                // Message
                final StreamResponseMessage responseMessage = new StreamResponseMessage(responseOperation);

                // Headers
                responseMessage.setHeaders(new UpnpHeaders(HeaderUtil.get(httpResponse)));

                // Body
                final byte[] bytes = httpResponse.getContent();
                if (bytes == null || 0 == bytes.length) {
                    logger.trace("HTTP response message has no entity");

                    return responseMessage;
                }

                if (responseMessage.isContentTypeMissingOrText()) {
                    logger.trace("HTTP response message contains text entity");
                } else {
                    logger.trace("HTTP response message contains binary entity");
                }

                responseMessage.setBodyCharacters(bytes);

                return responseMessage;
            } catch (final RuntimeException e) {
                logger.error("Request: {} failed", request, e);
                throw e;
            }
        };
    }

    @Override
    protected void abort(Request request) {
        request.abort(new Exception("Request aborted by API"));
    }

    @Override
    protected boolean logExecutionException(Throwable t) {
        if (t == null) {
            return false;
        }

        if (t instanceof IllegalStateException) {
            // TODO: Document when/why this happens and why we can ignore it, violating the
            // logging rules of the StreamClient#sendRequest() method
            logger.trace("Illegal state: {}", t.getMessage());
            return true;
        }

        String msg = t.getMessage();
        if (msg != null && msg.contains("HTTP protocol violation")) {
            SpecificationViolationReporter.report(msg);
            return true;
        }

        return false;
    }

    @Override
    public void stop() {
        logger.trace("Shutting down HTTP client connection manager/pool");
        try {
            httpClient.stop();
        } catch (Exception e) {
            logger.info("Shutting down of HTTP client threw exception", e);
        }
    }

    protected <O extends UpnpOperation> ContentProvider.Typed createContentProvider(final UpnpMessage<O> upnpMessage) {
        if (upnpMessage.getBodyType().equals(UpnpMessage.BodyType.STRING)) {
            logger.trace("Preparing HTTP request entity as String");
            return new StringContentProvider(upnpMessage.getBodyString(), upnpMessage.getContentTypeCharset());
        } else {
            logger.trace("Preparing HTTP request entity as byte[]");
            return new BytesContentProvider(upnpMessage.getBodyBytes());
        }
    }

    private static class LimitedResponseHeadersTransport extends HttpClientTransportOverHTTP {

        @Override
        protected SelectorManager newSelectorManager(HttpClient client) {
            return new ClientSelectorManager(client, getSelectors()) {
                @Override
                protected EndPoint newEndPoint(SelectableChannel channel, ManagedSelector selector, SelectionKey key) {
                    var endPoint = new LimitedResponseEndPoint(channel, selector, key, getScheduler());
                    endPoint.setIdleTimeout(client.getIdleTimeout());
                    return endPoint;
                }
            };
        }

        @Override
        protected HttpConnectionOverHTTP newHttpConnection(EndPoint endPoint, HttpDestination destination,
                Promise<Connection> promise) {
            return new HttpConnectionOverHTTP(endPoint, destination, promise) {
                @Override
                protected HttpChannelOverHTTP newHttpChannel() {
                    return new HttpChannelOverHTTP(this) {
                        @Override
                        protected HttpReceiverOverHTTP newHttpReceiver() {
                            return new LimitedResponseHeadersReceiver(this,
                                    ((LimitedResponseEndPoint) endPoint).budget);
                        }
                    };
                }
            };
        }
    }

    private static final class LimitedResponseEndPoint extends SocketChannelEndPoint {
        private final ResponseMetadataBudget budget = new ResponseMetadataBudget();

        LimitedResponseEndPoint(SelectableChannel channel, ManagedSelector selector, SelectionKey key,
                Scheduler scheduler) {
            super(channel, selector, key, scheduler);
        }

        @Override
        public int fill(ByteBuffer target) throws IOException {
            budget.checkBeforeRead();
            int read = super.fill(target);
            if (read > 0) {
                budget.read(read);
            }
            return read;
        }
    }

    private static final class LimitedResponseHeadersReceiver extends HttpReceiverOverHTTP {
        private final ResponseMetadataBudget budget;

        LimitedResponseHeadersReceiver(HttpChannelOverHTTP channel, ResponseMetadataBudget budget) {
            super(channel);
            this.budget = budget;
        }

        @Override
        public boolean headerComplete() {
            budget.parsed(0, unreadBytes());
            return super.headerComplete();
        }

        @Override
        public boolean content(ByteBuffer body) {
            budget.parsed(body.remaining(), unreadBytes());
            return super.content(body);
        }

        @Override
        public boolean messageComplete() {
            budget.parsed(0, unreadBytes());
            return super.messageComplete();
        }

        // The parser has moved the response buffer past the headers or the part of the body which it reports
        private int unreadBytes() {
            ByteBuffer buffer = getResponseBuffer();
            return buffer == null ? 0 : buffer.remaining();
        }
    }

    /**
     * Jetty 9 has no configurable parser limit. Charge bytes at the socket so incomplete metadata cannot grow past
     * the limit plus one read buffer. The parser reports the end of the headers, every part of the body and the end
     * of the message. The metadata it consumed until then is checked exactly and the count starts again with the
     * bytes it has not parsed yet. The limit therefore applies to each run of bytes outside the body, and the framing
     * of a body which is sent in many small chunks does not add up.
     */
    static final class ResponseMetadataBudget {
        private int bytesSinceParsed;

        void checkBeforeRead() throws IOException {
            if (bytesSinceParsed > MAX_RESPONSE_HEADERS_SIZE) {
                throw new IOException("HTTP response metadata exceeds " + MAX_RESPONSE_HEADERS_SIZE + " bytes");
            }
        }

        void read(int length) {
            bytesSinceParsed += length;
        }

        /**
         * @param bodyBytes length of the part of the body which ends what the parser consumed, if any
         * @param unreadBytes bytes which were read from the socket and are not parsed yet
         */
        void parsed(int bodyBytes, int unreadBytes) {
            if (bytesSinceParsed - bodyBytes - unreadBytes > MAX_RESPONSE_HEADERS_SIZE) {
                throw new BadMessageException(HttpStatus.REQUEST_HEADER_FIELDS_TOO_LARGE_431,
                        "HTTP response metadata exceeds " + MAX_RESPONSE_HEADERS_SIZE + " bytes");
            }
            bytesSinceParsed = unreadBytes;
        }
    }

    private QueuedThreadPool createThreadPool(String consumerName, int minThreads, int maxThreads,
            int keepAliveTimeout) {
        QueuedThreadPool queuedThreadPool = new QueuedThreadPool(maxThreads, minThreads, keepAliveTimeout);
        queuedThreadPool.setName(consumerName);
        queuedThreadPool.setDaemon(true);
        return queuedThreadPool;
    }
}
