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
package org.jupnp.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.mock.MockProtocolFactory;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.protocol.ReceivingSync;
import org.jupnp.transport.spi.UpnpStream;

/**
 * Checks how a stream server receives request bodies. The router processes requests on a single thread here, so a
 * stream server that waits for a request body on the router's thread holds up every other request until the body is
 * complete.
 */
public abstract class StreamServerRequestBodyTest {

    /**
     * Upper limit for everything the tests wait for, only reached if a test fails.
     */
    protected static final int TIMEOUT_MILLIS = 15_000;

    private static final int LONG_REQUEST_BODY_TIMEOUT_SECONDS = 60;
    private static final int SHORT_REQUEST_BODY_TIMEOUT_SECONDS = 1;

    private final AtomicInteger dispatchedRequests = new AtomicInteger();
    private final List<String> processedBodies = new CopyOnWriteArrayList<>();
    private ExecutorService routerExecutor;
    private Router router;

    /**
     * Starts a stream server on 127.0.0.1 that passes requests to the given router. Its connections must not time
     * out while idle for {@link #TIMEOUT_MILLIS}, so that only the request body timeout ends a stalled request.
     *
     * @param router receives the requests
     * @param requestBodyTimeoutSeconds how long the server waits for a request body
     * @return the port the server listens on
     */
    protected abstract int startServer(Router router, int requestBodyTimeoutSeconds) throws Exception;

    protected abstract void stopServer() throws Exception;

    @BeforeEach
    void createRouter() {
        routerExecutor = Executors.newSingleThreadExecutor();
        MockProtocolFactory protocolFactory = new MockProtocolFactory() {
            @Override
            public ReceivingSync createReceivingSync(StreamRequestMessage requestMessage) {
                return new ReceivingSync<StreamRequestMessage, StreamResponseMessage>(null, requestMessage) {
                    @Override
                    protected StreamResponseMessage executeSync() {
                        processedBodies.add(getInputMessage().hasBody() ? getInputMessage().getBodyString() : "");
                        return new StreamResponseMessage("processed");
                    }
                };
            }
        };
        router = new MockRouter(new MockUpnpServiceConfiguration(), protocolFactory) {
            @Override
            public void received(UpnpStream stream) {
                dispatchedRequests.incrementAndGet();
                routerExecutor.execute(stream);
            }
        };
    }

    @AfterEach
    void stop() throws Exception {
        try {
            stopServer();
        } finally {
            routerExecutor.shutdownNow();
        }
    }

    @Test
    void slowRequestBodyDoesNotHoldUpOtherRequests() throws Exception {
        int port = startServer(router, LONG_REQUEST_BODY_TIMEOUT_SECONDS);
        try (Socket slow = connect(port); Socket other = connect(port)) {
            // With "Expect: 100-continue" the server confirms that it has started to wait for the body
            send(slow, "POST /control HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: text/xml\r\n"
                    + "Content-Length: 12\r\nExpect: 100-continue\r\nConnection: close\r\n\r\n");
            assertEquals(100, readStatus(slow));
            send(slow, "<slow");

            send(other, "GET /description.xml HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n");
            assertEquals(200, readStatus(other), "Request on another connection while the body is incomplete");
            readToEnd(other);

            send(slow, " body/>");
            assertEquals(200, readStatus(slow));
            readToEnd(slow);
        }
        assertEquals(List.of("", "<slow body/>"), processedBodies);
    }

    @Test
    void requestBodyDeclaredLargerThanTheLimitIsRejected() throws Exception {
        int port = startServer(router, LONG_REQUEST_BODY_TIMEOUT_SECONDS);
        try (Socket socket = connect(port)) {
            // Some containers (e.g. Jetty 9) only pass a request on when the first bytes of its body arrive
            send(socket, "POST /control HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: text/xml\r\nContent-Length: "
                    + (UpnpStream.MAX_REQUEST_BODY_SIZE + 1) + "\r\n\r\n<large");
            assertEquals(413, readStatus(socket));
        }
        assertEquals(0, dispatchedRequests.get());
    }

    @Test
    void requestBodyLargerThanTheLimitIsRejected() throws Exception {
        int port = startServer(router, LONG_REQUEST_BODY_TIMEOUT_SECONDS);
        try (Socket socket = connect(port)) {
            // Chunked, so the server only notices the size while reading the body. The last chunk never follows,
            // the server has to answer once it has read one byte too many.
            int size = UpnpStream.MAX_REQUEST_BODY_SIZE + 1;
            send(socket, "POST /control HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: text/xml\r\n"
                    + "Transfer-Encoding: chunked\r\n\r\n" + Integer.toHexString(size) + "\r\n");
            OutputStream out = socket.getOutputStream();
            out.write(new byte[size]);
            out.flush();
            assertEquals(413, readStatus(socket));
        }
        assertEquals(0, dispatchedRequests.get());
    }

    @Test
    void requestBodyNotReceivedInTimeIsRejected() throws Exception {
        int port = startServer(router, SHORT_REQUEST_BODY_TIMEOUT_SECONDS);
        try (Socket socket = connect(port)) {
            send(socket, "POST /control HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: text/xml\r\nContent-Length: 12\r\n"
                    + "\r\n<late");
            // The server may answer or just close the connection, but not wait any longer for the body
            int status;
            try {
                status = readStatus(socket);
            } catch (EOFException | SocketException e) {
                status = -1;
            }
            assertTrue(status == 408 || status == -1, "Unexpected response status " + status);
        }
        assertEquals(0, dispatchedRequests.get());
    }

    @Test
    void getRequest() throws Exception {
        int port = startServer(router, LONG_REQUEST_BODY_TIMEOUT_SECONDS);
        assertEquals(200, exchange(port, "GET /description.xml HTTP/1.1\r\nHost: 127.0.0.1\r\n"));
        assertEquals(List.of(""), processedBodies);
    }

    @Test
    void soapRequest() throws Exception {
        int port = startServer(router, LONG_REQUEST_BODY_TIMEOUT_SECONDS);
        String body = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>"
                + "<u:GetStatus xmlns:u=\"urn:schemas-upnp-org:service:SwitchPower:1\"/></s:Body></s:Envelope>";
        assertEquals(200, exchange(port,
                "POST /control HTTP/1.1\r\nHost: 127.0.0.1\r\n" + "Content-Type: text/xml; charset=\"utf-8\"\r\n"
                        + "SOAPACTION: \"urn:schemas-upnp-org:service:SwitchPower:1#GetStatus\"\r\nContent-Length: "
                        + body.getBytes(StandardCharsets.UTF_8).length + "\r\n",
                body));
        assertEquals(List.of(body), processedBodies);
    }

    @Test
    void chunkedRequest() throws Exception {
        int port = startServer(router, LONG_REQUEST_BODY_TIMEOUT_SECONDS);
        assertEquals(200,
                exchange(port,
                        "NOTIFY /event HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: text/xml\r\n"
                                + "NT: upnp:event\r\nNTS: upnp:propchange\r\nSEQ: 0\r\nTransfer-Encoding: chunked\r\n",
                        "8\r\n<e:prope\r\n8\r\nrtyset/>\r\n0\r\n\r\n"));
        assertEquals(List.of("<e:propertyset/>"), processedBodies);
    }

    @Test
    void requestWithoutBody() throws Exception {
        int port = startServer(router, LONG_REQUEST_BODY_TIMEOUT_SECONDS);
        assertEquals(200, exchange(port, "SUBSCRIBE /event HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                + "CALLBACK: <http://127.0.0.1/callback>\r\nNT: upnp:event\r\nTIMEOUT: Second-1800\r\n"));
        assertEquals(List.of(""), processedBodies);
    }

    private static Socket connect(int port) throws IOException {
        Socket socket = new Socket("127.0.0.1", port);
        socket.setSoTimeout(TIMEOUT_MILLIS);
        return socket;
    }

    private static void send(Socket socket, String data) throws IOException {
        OutputStream out = socket.getOutputStream();
        out.write(data.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /**
     * Sends a request on a new connection and reads the response.
     *
     * @param head the request line and header fields, without the empty line that ends them
     * @param body the request body, if any
     * @return the response status
     */
    private static int exchange(int port, String head, String... body) throws IOException {
        try (Socket socket = connect(port)) {
            send(socket, head + "Connection: close\r\n\r\n" + String.join("", body));
            int status = readStatus(socket);
            readToEnd(socket);
            return status;
        }
    }

    /**
     * Reads the status line and header fields of a response.
     *
     * @return the response status
     */
    private static int readStatus(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        StringBuilder head = new StringBuilder();
        while (head.length() < 4 || head.lastIndexOf("\r\n\r\n") != head.length() - 4) {
            int b = in.read();
            if (b == -1) {
                throw new EOFException("Connection closed after: " + head);
            }
            head.append((char) b);
        }
        // "HTTP/1.1 200 OK"
        return Integer.parseInt(head.substring(9, 12));
    }

    /**
     * Reads the rest of a response, until the server closes the connection.
     */
    private static void readToEnd(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        byte[] buffer = new byte[1024];
        while (in.read(buffer) != -1) {
            // Discard
        }
    }
}
