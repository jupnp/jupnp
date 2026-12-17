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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

import javax.servlet.AsyncContext;
import javax.servlet.AsyncEvent;
import javax.servlet.AsyncListener;
import javax.servlet.http.HttpServletResponse;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jupnp.model.message.Connection;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.protocol.ReceivingSync;

class AsyncServletUpnpStreamTest {

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void failedExchangeCompletesOnceWithoutReportingSuccess(boolean timeout) throws Exception {
        AtomicInteger status = new AtomicInteger(HttpServletResponse.SC_OK);
        HttpServletResponse response = proxy(HttpServletResponse.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "isCommitted":
                    return true;
                case "setStatus":
                    status.set((int) args[0]);
                    return null;
                default:
                    throw new AssertionError(method);
            }
        });

        AtomicInteger completionCalls = new AtomicInteger();
        AsyncListener[] registeredListener = new AsyncListener[1];
        AsyncContext context = proxy(AsyncContext.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "addListener":
                    registeredListener[0] = (AsyncListener) args[0];
                    return null;
                case "getResponse":
                    return response;
                case "complete":
                    completionCalls.incrementAndGet();
                    registeredListener[0].onComplete(new AsyncEvent((AsyncContext) proxy, null, response));
                    return null;
                default:
                    throw new AssertionError(method);
            }
        });

        AtomicInteger failures = new AtomicInteger();
        AtomicInteger successes = new AtomicInteger();
        AsyncServletUpnpStream stream = new AsyncServletUpnpStream(null, context, null) {
            {
                responseMessage = new StreamResponseMessage(UpnpResponse.Status.OK);
                syncProtocol = new ReceivingSync<StreamRequestMessage, StreamResponseMessage>(null, null) {
                    @Override
                    protected StreamResponseMessage executeSync() {
                        return responseMessage;
                    }

                    @Override
                    public void responseException(Throwable failure) {
                        failures.incrementAndGet();
                    }

                    @Override
                    public void responseSent(StreamResponseMessage response) {
                        successes.incrementAndGet();
                    }
                };
            }

            @Override
            protected Connection createConnection() {
                throw new AssertionError("Closed exchange was processed");
            }
        };

        AsyncEvent event = new AsyncEvent(context, null, response, new IOException("Connection closed"));
        if (timeout) {
            stream.onTimeout(event);
        } else {
            stream.onError(event);
        }
        stream.onError(event);
        stream.run();

        assertEquals(1, completionCalls.get());
        assertEquals(1, failures.get());
        assertEquals(0, successes.get());
        assertEquals(HttpServletResponse.SC_OK, status.get());
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }
}
