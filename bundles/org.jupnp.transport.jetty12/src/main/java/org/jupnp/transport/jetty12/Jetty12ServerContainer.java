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

import java.io.ByteArrayOutputStream;
import java.util.concurrent.TimeUnit;

import org.eclipse.jetty.http.HttpException;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.NetworkConnector;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.eclipse.jetty.util.thread.Scheduler;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.transport.Router;
import org.jupnp.transport.spi.UpnpStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A wrapper of a <code>org.eclipse.jetty.server.Server</code>, built on the Jetty 12.x core API (no
 * servlets required).
 * <p>
 * Mirrors <code>org.jupnp.transport.jetty9.Jetty9ServletContainer</code>'s pattern: one shared
 * {@link Server}/thread pool with one {@link ServerConnector} added per bind address, instead of a separate
 * Jetty server and thread pool per address. Only one context/handler is registered, to handle UPnP requests.
 * </p>
 * <p>
 * A container serves exactly one UPnP stack at a time: the handler passes the requests of all connectors to the
 * {@link Router} of the first connector, and {@link #stopIfRunning()} stops all of them. The shared
 * {@link #INSTANCE} is therefore only suitable if a process never runs two stacks at once; otherwise give each
 * stack its own instance.
 * </p>
 *
 * @author Holger Friedrich - initial contribution
 */
public class Jetty12ServerContainer {

    private final Logger logger = LoggerFactory.getLogger(Jetty12ServerContainer.class);

    // Shared instance, for processes with a single UPnP stack
    public static final Jetty12ServerContainer INSTANCE = new Jetty12ServerContainer();

    protected Server server;

    /**
     * Creates a container with its own Jetty server, independent of the shared {@link #INSTANCE}.
     */
    public Jetty12ServerContainer() {
        resetServer();
    }

    /**
     * Opens and adds a connector for the given bind address, registering the shared UPnP handler on first use.
     *
     * @return the local port the connector was bound to
     * @throws IllegalStateException if this container already serves the router of another UPnP stack
     */
    public synchronized int addConnector(String host, int port, Router router) throws Exception {
        if (server.getConnectors().length == 0) {
            // Nothing is served yet. Also replaces a handler left behind by a router whose first connector
            // could not be opened.
            server.setHandler(new UpnpHandler(router));
        } else if (server.getHandler() instanceof UpnpHandler upnpHandler && upnpHandler.router != router) {
            // The requests on this connector would be answered by the other stack, from its registry
            throw new IllegalStateException("Container already serves another UPnP stack, use one container per stack");
        }

        ServerConnector connector = new ServerConnector(server);
        connector.setHost(host);
        connector.setPort(port);

        try {
            // Open immediately so we can get the assigned local port
            connector.open();

            // Only add if open() succeeded
            server.addConnector(connector);

            // starts the connector if the server is started (server starts all connectors when started)
            if (server.isStarted()) {
                connector.start();
            }
        } catch (Exception e) {
            // connector.open() may have already bound the server socket; if anything after that point
            // fails, close it explicitly so the port isn't leaked.
            connector.close();
            throw e;
        }
        return connector.getLocalPort();
    }

    public synchronized void startIfNotRunning() {
        if (server.getConnectors().length == 0) {
            // Stream servers call this from an executor task, which might only run after stopIfRunning() has
            // replaced the server. Starting that empty server would leave its threads running with nobody to stop
            // them, and a started server doesn't accept the handler of the next addConnector() call.
            logger.debug("Not starting Jetty server, it has no connector");
            return;
        }
        if (!server.isStarted() && !server.isStarting()) {
            logger.info("Starting Jetty server...");
            try {
                server.start();
            } catch (Exception e) {
                logger.error("Couldn't start Jetty server", e);
                throw new RuntimeException("Couldn't start Jetty server", e);
            }
        }
    }

    public synchronized void stopIfRunning() {
        if (!server.isStopped() && !server.isStopping()) {
            logger.info("Stopping Jetty server...");
            try {
                server.stop();
            } catch (Exception e) {
                logger.error("Couldn't stop Jetty server", e);
            } finally {
                resetServer();
            }
        } else if (server.getConnectors().length > 0) {
            // addConnector() binds a connector's socket immediately via NetworkConnector.open(), independent
            // of the shared server's own start/stop lifecycle. If the server itself never started -- e.g.
            // router initialization failing after one or more stream servers called init() but before the
            // executor actually runs them -- server.isStopped() is already true here, so the branch above
            // never runs and never asks the connector to close, leaking the bound port. Close any such
            // connectors directly instead.
            for (Connector connector : server.getConnectors()) {
                if (connector instanceof NetworkConnector networkConnector) {
                    networkConnector.close();
                }
            }
            resetServer();
        }
    }

    protected void resetServer() {
        QueuedThreadPool threadPool = new QueuedThreadPool();
        threadPool.setName("jupnp-jetty-server");
        threadPool.setDaemon(true);
        server = new Server(threadPool);
    }

    protected static class UpnpHandler extends Handler.Abstract {

        /**
         * How long a client may take to send a request body. The connector's idle timeout doesn't limit this, it
         * starts over with every byte received.
         */
        private static final long REQUEST_BODY_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(30);

        private final Router router;
        private final long requestBodyTimeoutMillis;

        public UpnpHandler(Router router) {
            this(router, REQUEST_BODY_TIMEOUT_MILLIS);
        }

        UpnpHandler(Router router, long requestBodyTimeoutMillis) {
            super();
            this.router = router;
            this.requestBodyTimeoutMillis = requestBodyTimeoutMillis;
        }

        @Override
        public boolean handle(Request request, Response response, Callback callback) throws Exception {
            // The stream is executed asynchronously on the router's stream server executor,
            // the callback is completed when the response has been written
            if (UpnpRequest.Method.GET.getHttpName().equals(request.getMethod())) {
                // No body expected for a GET request, the stream doesn't read one either
                received(request, new Jetty12UpnpStream(router.getProtocolFactory(), request, response, callback));
            } else if (request.getLength() > UpnpStream.MAX_REQUEST_BODY_SIZE) {
                Response.writeError(request, response, callback, HttpStatus.PAYLOAD_TOO_LARGE_413);
            } else {
                // That executor is shared by the whole UPnP stack, so don't let the stream wait there for a body that
                // the client may send as slowly as it likes: collect the body first, without blocking any thread.
                new RequestBodyReader(request, response, callback).start();
            }
            return true;
        }

        private void received(Request request, Jetty12UpnpStream stream) {
            // The router reports rejection directly. Jetty can also fail an admitted exchange while it is queued.
            request.addFailureListener(stream::rejected);
            router.received(stream);
        }

        /**
         * Collects a request body with non-blocking reads and hands the request to the router once the body is
         * complete. While the client is sending it, the request holds its connection and at most
         * {@link UpnpStream#MAX_REQUEST_BODY_SIZE} bytes of memory, but no thread, and for no longer than the
         * request body timeout.
         */
        private class RequestBodyReader implements Runnable {

            private final Request request;
            private final Response response;
            private final Callback callback;
            private final ByteArrayOutputStream body = new ByteArrayOutputStream();

            // Guarded by this, so that the timeout can't fail the request while run() is reading it
            private Scheduler.Task timeout;
            private boolean finished;

            RequestBodyReader(Request request, Response response, Callback callback) {
                this.request = request;
                this.response = response;
                this.callback = callback;
            }

            void start() {
                synchronized (this) {
                    timeout = request.getComponents().getScheduler().schedule(this::onTimeout, requestBodyTimeoutMillis,
                            TimeUnit.MILLISECONDS);
                }
                run();
            }

            /**
             * Reads what has arrived of the body, Jetty calls this again once more is available.
             */
            @Override
            public void run() {
                Runnable completion;
                synchronized (this) {
                    completion = readAvailableContent();
                }
                if (completion != null) {
                    completion.run();
                }
            }

            /**
             * @return what completes the exchange once the body is complete or can't be read, otherwise
             *         <code>null</code>
             */
            private Runnable readAvailableContent() {
                while (!finished) {
                    Content.Chunk chunk = request.read();
                    if (chunk == null) {
                        request.demand(this);
                        return null;
                    }
                    try {
                        if (Content.Chunk.isFailure(chunk)) {
                            Throwable failure = chunk.getFailure();
                            return finish(() -> callback.failed(failure));
                        }
                        int length = chunk.remaining();
                        if (length > UpnpStream.MAX_REQUEST_BODY_SIZE - body.size()) {
                            return finish(() -> Response.writeError(request, response, callback,
                                    HttpStatus.PAYLOAD_TOO_LARGE_413));
                        }
                        if (length > 0) {
                            byte[] bytes = new byte[length];
                            chunk.getByteBuffer().get(bytes);
                            body.write(bytes, 0, length);
                        }
                        if (chunk.isLast()) {
                            byte[] requestBody = body.toByteArray();
                            return finish(() -> received(request, new Jetty12UpnpStream(router.getProtocolFactory(),
                                    request, response, callback, requestBody)));
                        }
                    } finally {
                        chunk.release();
                    }
                }
                return null;
            }

            private Runnable finish(Runnable completion) {
                finished = true;
                timeout.cancel();
                return completion;
            }

            private void onTimeout() {
                synchronized (this) {
                    if (!finished) {
                        // Hands this failure to the pending read, so that run() fails the exchange
                        request.fail(new HttpException.RuntimeException(HttpStatus.REQUEST_TIMEOUT_408,
                                "Request body not received within " + requestBodyTimeoutMillis + " ms"));
                    }
                }
            }
        }
    }
}
