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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.protocol.ProtocolFactory;
import org.jupnp.protocol.ReceivingSync;
import org.jupnp.transport.Router;
import org.jupnp.transport.spi.UpnpStream;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Checks that {@link AsyncServlet} reads request bodies with the container's non-blocking I/O, in place of a servlet
 * container: the tests decide when more of a body arrives and call the {@link ReadListener} like a container would.
 * The router processes requests on a single thread.
 */
class AsyncServletTest {

    /**
     * Upper limit for everything the tests wait for, only reached if a test fails.
     */
    private static final long TIMEOUT_SECONDS = 15;

    private final ExecutorService routerExecutor = Executors.newSingleThreadExecutor();
    private final List<UpnpStream> dispatchedStreams = new CopyOnWriteArrayList<>();
    private final List<String> processedBodies = new CopyOnWriteArrayList<>();
    private AsyncServlet servlet;

    @BeforeEach
    void createServlet() {
        ProtocolFactory protocolFactory = fake(ProtocolFactory.class,
                Map.of("createReceivingSync",
                        args -> new ReceivingSync<StreamRequestMessage, StreamResponseMessage>(null,
                                (StreamRequestMessage) args[0]) {
                            @Override
                            protected StreamResponseMessage executeSync() {
                                processedBodies
                                        .add(getInputMessage().hasBody() ? getInputMessage().getBodyString() : "");
                                return new StreamResponseMessage(UpnpResponse.Status.OK);
                            }
                        }));
        Router router = fake(Router.class, Map.of("getProtocolFactory", args -> protocolFactory, "received", args -> {
            UpnpStream stream = (UpnpStream) args[0];
            dispatchedStreams.add(stream);
            routerExecutor.execute(stream);
            return null;
        }));
        servlet = new AsyncServlet(router, new ServletStreamServerConfigurationImpl(null, 0, 60));
    }

    @AfterEach
    void stopRouter() {
        routerExecutor.shutdownNow();
    }

    @Test
    void slowRequestBodyDoesNotHoldUpOtherRequests() throws Exception {
        Exchange slow = new Exchange("POST", 12);
        slow.input.add("<slow");
        servlet.service(slow.request, slow.response);
        slow.deliver();
        assertTrue(dispatchedStreams.isEmpty(), "Request passed on before its body is complete");

        Exchange other = new Exchange("GET", -1);
        servlet.service(other.request, other.response);
        assertTrue(other.completed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertEquals(200, other.status);

        slow.input.add(" body/>");
        slow.input.end();
        slow.deliver();
        assertTrue(slow.completed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertEquals(200, slow.status);
        assertEquals(List.of("", "<slow body/>"), processedBodies);
    }

    @Test
    void requestBodyDeclaredLargerThanTheLimitIsRejected() throws Exception {
        Exchange large = new Exchange("POST", UpnpStream.MAX_REQUEST_BODY_SIZE + 1);
        servlet.service(large.request, large.response);
        assertEquals(0, large.completed.getCount());
        assertEquals(413, large.status);
        assertNull(large.input.listener);
        assertTrue(dispatchedStreams.isEmpty());
    }

    @Test
    void requestBodyLargerThanTheLimitIsRejected() throws Exception {
        Exchange large = new Exchange("POST", -1);
        servlet.service(large.request, large.response);
        large.input.add(new byte[UpnpStream.MAX_REQUEST_BODY_SIZE]);
        large.deliver();
        assertEquals(1, large.completed.getCount());
        large.input.add(new byte[1]);
        large.deliver();
        assertEquals(0, large.completed.getCount());
        assertEquals(413, large.status);
        assertTrue(dispatchedStreams.isEmpty());
    }

    @Test
    void requestBodyNotReceivedInTimeIsRejected() throws Exception {
        Exchange late = new Exchange("POST", 12);
        late.input.add("<late");
        servlet.service(late.request, late.response);
        late.deliver();
        late.timeout();
        assertEquals(0, late.completed.getCount());
        assertEquals(408, late.status);

        // Too late
        late.input.add(" body/>");
        late.input.end();
        late.deliver();
        assertTrue(dispatchedStreams.isEmpty());
    }

    @Test
    void requestBodyReadErrorCompletesTheRequest() throws Exception {
        Exchange failing = new Exchange("POST", 12);
        failing.input.add("<fail");
        servlet.service(failing.request, failing.response);
        failing.deliver();
        failing.input.listener.onError(new IOException("Connection reset"));
        assertEquals(0, failing.completed.getCount());
        assertEquals(500, failing.status);
        assertTrue(dispatchedStreams.isEmpty());
    }

    @Test
    void getRequestIsPassedOnWithoutReadingABody() throws Exception {
        Exchange get = new Exchange("GET", -1);
        servlet.service(get.request, get.response);
        assertEquals(1, dispatchedStreams.size());
        assertNull(get.input.listener);
        assertTrue(get.completed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertEquals(List.of(""), processedBodies);
    }

    /**
     * A request with a body that arrives when the test says so.
     */
    private static class Exchange {
        final FakeInputStream input = new FakeInputStream();
        final List<AsyncListener> listeners = new CopyOnWriteArrayList<>();
        final CountDownLatch completed = new CountDownLatch(1);
        volatile int status = HttpServletResponse.SC_OK;
        HttpServletRequest request;
        HttpServletResponse response;
        AsyncContext asyncContext;

        Exchange(String method, long contentLength) {
            response = fake(HttpServletResponse.class, Map.of("setStatus", args -> {
                status = (int) args[0];
                return null;
            }, "getStatus", args -> status));
            asyncContext = fake(AsyncContext.class,
                    Map.of("getRequest", args -> request, "getResponse", args -> response, "addListener", args -> {
                        listeners.add((AsyncListener) args[0]);
                        return null;
                    }, "complete", args -> {
                        completed.countDown();
                        return null;
                    }));
            request = fake(HttpServletRequest.class, Map.of("getMethod", args -> method, "getRequestURI",
                    args -> "/control", "getHeaderNames", args -> Collections.enumeration(List.of("Content-Type")),
                    "getHeaders", args -> Collections.enumeration(List.of("text/xml")), "getContentLengthLong",
                    args -> contentLength, "getInputStream", args -> input, "startAsync", args -> asyncContext));
        }

        /**
         * Calls the read listener like a container does when more of the body has arrived.
         */
        void deliver() throws IOException {
            if (input.isReady()) {
                input.listener.onDataAvailable();
            }
            if (input.isFinished()) {
                input.listener.onAllDataRead();
            }
        }

        /**
         * Calls the asynchronous listeners like a container does when the asynchronous request times out.
         */
        void timeout() throws IOException {
            for (AsyncListener listener : listeners) {
                listener.onTimeout(new AsyncEvent(asyncContext));
            }
        }
    }

    /**
     * Has only the data the test has added so far, like a container that is still waiting for the rest of a body.
     */
    private static class FakeInputStream extends ServletInputStream {
        private final Deque<ByteBuffer> data = new ArrayDeque<>();
        private boolean end;
        ReadListener listener;

        synchronized void add(String bytes) {
            add(bytes.getBytes(StandardCharsets.UTF_8));
        }

        synchronized void add(byte[] bytes) {
            data.add(ByteBuffer.wrap(bytes));
        }

        synchronized void end() {
            end = true;
        }

        @Override
        public synchronized boolean isFinished() {
            return end && data.isEmpty();
        }

        @Override
        public synchronized boolean isReady() {
            return end || !data.isEmpty();
        }

        @Override
        public synchronized void setReadListener(ReadListener readListener) {
            listener = readListener;
        }

        @Override
        public synchronized int read() throws IOException {
            byte[] b = new byte[1];
            return read(b, 0, 1) == -1 ? -1 : b[0] & 0xFF;
        }

        @Override
        public synchronized int read(byte[] b, int off, int len) throws IOException {
            if (!isReady()) {
                // Blocks in a container
                throw new IllegalStateException("No data available");
            }
            ByteBuffer next = data.peek();
            if (next == null) {
                return -1;
            }
            int read = Math.min(len, next.remaining());
            next.get(b, off, read);
            if (!next.hasRemaining()) {
                data.remove();
            }
            return read;
        }
    }

    /**
     * @return an implementation of the given interface with the given methods, all others return null, false or 0
     */
    private static <T> T fake(Class<T> type, Map<String, Function<Object[], Object>> methods) {
        return type.cast(Proxy.newProxyInstance(AsyncServletTest.class.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> {
                    Function<Object[], Object> implementation = methods.get(method.getName());
                    if (implementation != null) {
                        return implementation.apply(args);
                    }
                    switch (method.getName()) {
                        case "equals":
                            return proxy == args[0];
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "toString":
                            return "fake " + type.getSimpleName();
                        default:
                            Class<?> returnType = method.getReturnType();
                            if (returnType == boolean.class) {
                                return false;
                            } else if (returnType == int.class) {
                                return 0;
                            } else if (returnType == long.class) {
                                return 0L;
                            }
                            return null;
                    }
                }));
    }
}
