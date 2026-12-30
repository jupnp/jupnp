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

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.eclipse.jetty.client.BufferingResponseListener;
import org.eclipse.jetty.client.BytesRequestContent;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.client.Result;
import org.eclipse.jetty.client.StringRequestContent;
import org.eclipse.jetty.http.HttpCookieStore;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpHeaders;
import org.jupnp.model.message.UpnpMessage;
import org.jupnp.model.message.UpnpOperation;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.transport.impl.StreamClientConfigurationImpl;
import org.jupnp.transport.spi.AbstractStreamClient;
import org.jupnp.transport.spi.InitializationException;
import org.jupnp.transport.spi.StreamClient;
import org.jupnp.util.SpecificationViolationReporter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Implementation based on <a href="https://jetty.org/">Jetty 12.x</a>.
 *
 * @author Victor Toni - initial contribution for Jetty 9
 * @author Holger Friedrich - adapted to Jetty 12
 */
public class Jetty12StreamClientImpl extends AbstractStreamClient<StreamClientConfigurationImpl, Request> {

    /**
     * Upper limit for everything in a response that is not the body: status line, header fields, chunk extensions and
     * trailer fields. UPnP responses stay far below this.
     */
    private static final int MAX_RESPONSE_HEADERS_SIZE = 64 * 1024;

    private final Logger logger = LoggerFactory.getLogger(StreamClient.class);

    protected final StreamClientConfigurationImpl configuration;
    protected final HttpClient httpClient;

    public Jetty12StreamClientImpl(StreamClientConfigurationImpl configuration) throws InitializationException {
        this.configuration = configuration;

        httpClient = new HttpClient();
        httpClient.setHttpCookieStore(new HttpCookieStore.Empty());
        // Redirects would bypass the HTTPS check in AbstractStreamClient.
        httpClient.setFollowRedirects(false);

        // These are some safety settings, we should never run into these timeouts as we
        // do our own expiration checking
        httpClient.setConnectTimeout((getConfiguration().getTimeoutSeconds() + 5) * 1000L);
        httpClient.setMaxConnectionsPerDestination(2);
        // A response may take as long as the request timeout, an idle connection must not be closed before that
        httpClient
                .setIdleTimeout(TimeUnit.SECONDS.toMillis(Math.max(60L, getConfiguration().getTimeoutSeconds() + 5L)));
        httpClient.setDestinationIdleTimeout(TimeUnit.SECONDS.toMillis(10));

        // Jetty's default of -1 means unlimited, the client would buffer header and trailer fields for as long as
        // the peer keeps sending them. Only the response body is limited (by BufferingResponseListener).
        httpClient.setMaxResponseHeadersSize(MAX_RESPONSE_HEADERS_SIZE);

        int cpus = Runtime.getRuntime().availableProcessors();
        int maxThreads = 5 * cpus;

        final QueuedThreadPool queuedThreadPool = createThreadPool("jupnp-jetty-client", 5, maxThreads, 60000);

        httpClient.setExecutor(queuedThreadPool);

        if (getConfiguration().getSocketBufferSize() != -1) {
            httpClient.setRequestBufferSize(getConfiguration().getSocketBufferSize());
            httpClient.setResponseBufferSize(getConfiguration().getSocketBufferSize());
        }

        try {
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
    public StreamClientConfigurationImpl getConfiguration() {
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
                request.body(createRequestContent(requestMessage));
                break;
            default:
        }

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
            request.headers(fields -> fields.add(HttpHeader.CONNECTION, "close"));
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
                final ContentResponse httpResponse = send(request);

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

    /**
     * Sends the request and waits for the complete response, like {@link Request#send()}.
     * <p>
     * That method retains the network buffer of every received fragment until the response is complete, and the peer
     * decides how small the fragments are. The listener used here copies the content of the fragments instead.
     * </p>
     */
    private static ContentResponse send(Request request) throws InterruptedException, ExecutionException {
        CompletableFuture<ContentResponse> completable = new CompletableFuture<>();
        request.send(new BufferingResponseListener() {
            @Override
            public void onComplete(Result result) {
                if (result.isFailed()) {
                    completable.completeExceptionally(result.getFailure());
                } else {
                    completable.complete(
                            ContentResponse.from(result.getResponse(), getContent(), getMediaType(), getEncoding()));
                }
            }
        });
        try {
            return completable.get();
        } catch (InterruptedException e) {
            // Nobody is waiting for the response anymore
            request.abort(e);
            throw e;
        }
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

    protected <O extends UpnpOperation> Request.Content createRequestContent(final UpnpMessage<O> upnpMessage) {
        if (upnpMessage.getBodyType().equals(UpnpMessage.BodyType.STRING)) {
            logger.trace("Preparing HTTP request entity as String");
            return new StringRequestContent(upnpMessage.getBodyString(), upnpMessage.getContentTypeCharset());
        } else {
            logger.trace("Preparing HTTP request entity as byte[]");
            return new BytesRequestContent(upnpMessage.getBodyBytes());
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
