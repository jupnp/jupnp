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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.eclipse.jetty.http.BadMessageException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.transport.jetty9.Jetty9StreamClientImpl.ResponseMetadataBudget;

import com.sun.net.httpserver.HttpServer;

class Jetty9ResponseMetadataTest {

    private static final int METADATA_LIMIT = 64 * 1024;

    @Test
    void checksIncompleteMetadataBeforeReadingMore() {
        ResponseMetadataBudget budget = new ResponseMetadataBudget();
        budget.read(METADATA_LIMIT);
        assertDoesNotThrow(budget::checkBeforeRead);
        budget.read(1);
        assertThrows(IOException.class, budget::checkBeforeRead);
        assertThrows(BadMessageException.class, () -> budget.parsed(0, 0));
    }

    @Test
    void creditsBodyAndCarriesReadAheadPastWhatWasParsed() {
        ResponseMetadataBudget budget = new ResponseMetadataBudget();
        budget.read(METADATA_LIMIT + 10);
        assertDoesNotThrow(() -> budget.parsed(8, 2));
        budget.read(METADATA_LIMIT - 2);
        assertDoesNotThrow(budget::checkBeforeRead);
        budget.read(1);
        assertThrows(IOException.class, budget::checkBeforeRead);
        assertThrows(BadMessageException.class, () -> budget.parsed(0, 0));
    }

    @Test
    void doesNotAddUpTheFramingOfBodyParts() {
        ResponseMetadataBudget budget = new ResponseMetadataBudget();
        for (int i = 0; i < METADATA_LIMIT; i++) {
            budget.read(8);
            budget.parsed(1, 3);
        }
        assertDoesNotThrow(budget::checkBeforeRead);
        assertDoesNotThrow(() -> budget.parsed(0, 0));
    }

    @Test
    void readsAnOrdinaryBodyLargerThanTheMetadataBudget() throws Exception {
        byte[] body = new byte[METADATA_LIMIT * 3];
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            server.start();
            Jetty9StreamClientImpl client = new Jetty9StreamClientImpl(
                    new Jetty9StreamClientConfigurationImpl(executor));
            try {
                URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
                var response = client.sendRequest(new StreamRequestMessage(UpnpRequest.Method.GET, uri));
                assertNotNull(response);
                assertArrayEquals(body, response.getBodyBytes());
            } finally {
                client.stop();
            }
        } finally {
            executor.shutdownNow();
            server.stop(0);
        }
    }

    @Test
    void readsABodyOfManySmallChunks() throws Exception {
        int chunks = 12_000;
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        response.write(ascii("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n"));
        for (int i = 0; i < chunks; i++) {
            response.write(ascii("10\r\n0123456789abcdef\r\n"));
        }
        response.write(ascii("0\r\n\r\n"));

        StreamResponseMessage message = send(response.toByteArray());

        assertNotNull(message);
        assertEquals(chunks * 16, message.getBodyBytes().length);
    }

    @Test
    void acceptsEveryKindOfMetadataBelowTheLimit() throws Exception {
        int size = METADATA_LIMIT - 1024;

        StreamResponseMessage message = send(response(size, size, size));

        assertNotNull(message);
        assertArrayEquals(ascii("hello world"), message.getBodyBytes());
    }

    // Just above the limit the parser has consumed the metadata when it is checked, the larger ones are still
    // incomplete when the client stops reading

    @ParameterizedTest
    @ValueSource(ints = { METADATA_LIMIT + 1024, 4 * METADATA_LIMIT })
    void rejectsHeadersAboveTheLimit(int size) throws Exception {
        assertNull(send(response(size, 0, 0)));
    }

    @ParameterizedTest
    @ValueSource(ints = { METADATA_LIMIT + 1024, 4 * METADATA_LIMIT })
    void rejectsMetadataBetweenBodyPartsAboveTheLimit(int size) throws Exception {
        assertNull(send(response(0, size, 0)));
    }

    @ParameterizedTest
    @ValueSource(ints = { METADATA_LIMIT + 1024, 4 * METADATA_LIMIT })
    void rejectsTrailersAboveTheLimit(int size) throws Exception {
        assertNull(send(response(0, 0, size)));
    }

    /**
     * A chunked response with the body "hello world" in two chunks.
     *
     * @param headers size of additional header fields
     * @param chunkExtension size of the extension of the second chunk
     * @param trailers size of the trailer fields
     */
    private byte[] response(int headers, int chunkExtension, int trailers) throws IOException {
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        response.write(ascii("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n" + fields(headers) + "\r\n"));
        response.write(ascii("6\r\nhello \r\n"));
        response.write(ascii("5" + (chunkExtension > 0 ? ";" + "x".repeat(chunkExtension - 1) : "") + "\r\nworld\r\n"));
        response.write(ascii("0\r\n" + fields(trailers) + "\r\n"));
        return response.toByteArray();
    }

    private String fields(int size) {
        StringBuilder fields = new StringBuilder();
        for (int i = 0; fields.length() < size; i++) {
            String name = "X-Padding-" + i + ": ";
            int value = Math.min(1024, size - fields.length()) - name.length() - 2;
            fields.append(name).append("x".repeat(Math.max(value, 0))).append("\r\n");
        }
        return fields.toString();
    }

    private byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    /**
     * Sends a request to a server which answers with exactly the given bytes.
     *
     * @return the response, or null if the client rejected it
     */
    private StreamResponseMessage send(byte[] response) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            executor.execute(() -> {
                try (Socket socket = server.accept()) {
                    InputStream input = socket.getInputStream();
                    // Until the empty line which ends the request
                    for (int lineLength = 0, read = input.read(); read != -1; read = input.read()) {
                        if (read == '\n' && lineLength == 0) {
                            break;
                        } else if (read != '\r') {
                            lineLength = read == '\n' ? 0 : lineLength + 1;
                        }
                    }
                    OutputStream output = socket.getOutputStream();
                    output.write(response);
                    output.flush();
                    // The client closes the connection, also when it accepts the response. If the server was first, a
                    // response which the client could not read completely would look like one which it rejected.
                    while (input.read() != -1) {
                        // Nothing is expected
                    }
                } catch (IOException e) {
                    // The client hangs up when it rejects the response
                }
            });
            // The time which the client takes for many chunks depends on the machine and on its logging
            Jetty9StreamClientImpl client = new Jetty9StreamClientImpl(
                    new Jetty9StreamClientConfigurationImpl(executor, 60));
            try {
                URI uri = URI.create("http://127.0.0.1:" + server.getLocalPort() + "/");
                return client.sendRequest(new StreamRequestMessage(UpnpRequest.Method.GET, uri));
            } finally {
                client.stop();
            }
        } finally {
            executor.shutdownNow();
        }
    }
}
