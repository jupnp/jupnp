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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jupnp.model.message.Connection;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

class ServletUpnpStreamTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(ServletUpnpStream.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @BeforeEach
    void attachAppender() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
    }

    /**
     * Some servlet containers decode line separators above ASCII in the path of a request.
     */
    @ParameterizedTest
    @CsvSource({ "GET, /a\u0085forged", "GET, /a\u2028forged", "FORGED\u0085, /" })
    void invalidRequestIsLoggedOnSingleLine(String requestMethod, String uri) {
        AtomicInteger status = new AtomicInteger();
        HttpServletRequest request = proxy(HttpServletRequest.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getMethod":
                    return requestMethod;
                case "getRequestURI":
                    return uri;
                default:
                    throw new AssertionError(method);
            }
        });
        HttpServletResponse response = proxy(HttpServletResponse.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "isCommitted":
                    return false;
                case "setStatus":
                    status.set((int) args[0]);
                    return null;
                default:
                    throw new AssertionError(method);
            }
        });

        new ServletUpnpStream(null) {
            @Override
            protected Connection createConnection() {
                throw new AssertionError("Invalid request was processed");
            }

            @Override
            protected HttpServletRequest getRequest() {
                return request;
            }

            @Override
            protected HttpServletResponse getResponse() {
                return response;
            }

            @Override
            protected void complete() {
            }
        }.run();

        assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, status.get());
        assertEquals(1, appender.list.size());
        String message = appender.list.get(0).getThrowableProxy().getMessage();
        assertTrue(message.toLowerCase().contains("forged"), message);
        assertFalse(message.matches("(?s).*[\\p{Cc}\u2028\u2029].*"), message);
        assertEquals(null, appender.list.get(0).getThrowableProxy().getCause());
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }
}
