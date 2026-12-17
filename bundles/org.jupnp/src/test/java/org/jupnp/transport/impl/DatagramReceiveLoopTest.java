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
package org.jupnp.transport.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class DatagramReceiveLoopTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(DatagramReceiveLoopTest.class.getName() + ".loop");
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final List<Long> pauses = new ArrayList<>();

    @BeforeEach
    void attachAppender() {
        appender.start();
        logger.setLevel(Level.DEBUG);
        logger.setAdditive(false);
        logger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
        logger.setLevel(null);
        logger.setAdditive(true);
        // Not all tests run the loop to its end on a thread of their own.
        Thread.interrupted();
    }

    /** A socket whose receive() calls fail, return or close the socket as given by the script. */
    private static class ScriptedSocket extends DatagramSocket {
        static final int FAIL = 0;
        static final int RECEIVE = 1;

        private final int[] script;
        private int position;

        ScriptedSocket(int... script) throws SocketException {
            super((SocketAddress) null);
            this.script = script;
        }

        @Override
        public void receive(DatagramPacket packet) throws SocketException {
            if (position == script.length) {
                close();
                throw new SocketException("closed");
            }
            if (script[position++] == FAIL) {
                throw new SocketException("simulated receive failure");
            }
        }
    }

    private List<Level> logLevels() {
        List<Level> levels = new ArrayList<>();
        for (ILoggingEvent event : appender.list) {
            levels.add(event.getLevel());
        }
        return levels;
    }

    @Test
    void consecutiveReceiveFailuresBackOffAndAreLoggedOnce() throws Exception {
        int[] script = new int[13];
        // ten failures, one datagram, one more failure, one more datagram
        script[10] = ScriptedSocket.RECEIVE;
        script[12] = ScriptedSocket.RECEIVE;
        try (DatagramSocket socket = new ScriptedSocket(script)) {
            DatagramReceiveLoop.receive(socket, () -> 640, packet -> {
            }, logger, (pausedSocket, millis) -> pauses.add(millis));
        }

        // The delay grows up to its limit and starts again after a datagram was received
        assertEquals(Arrays.asList(100L, 200L, 400L, 800L, 1600L, 3200L, 5000L, 5000L, 5000L, 5000L, 100L), pauses);

        // Only the first failure of a run is a warning with the exception, a recovery is reported once
        List<Level> expected = new ArrayList<>();
        expected.add(Level.WARN);
        for (int i = 0; i < 9; i++) {
            expected.add(Level.DEBUG);
        }
        expected.addAll(Arrays.asList(Level.INFO, Level.WARN, Level.INFO));
        assertEquals(expected, logLevels());
        for (ILoggingEvent event : appender.list) {
            assertEquals(event.getLevel() == Level.WARN, event.getThrowableProxy() != null, event.toString());
        }
    }

    @Test
    void processingFailureDoesNotDelayNextReceive() throws Exception {
        AtomicInteger processed = new AtomicInteger();
        try (DatagramSocket socket = new ScriptedSocket(ScriptedSocket.RECEIVE, ScriptedSocket.RECEIVE,
                ScriptedSocket.RECEIVE, ScriptedSocket.RECEIVE, ScriptedSocket.RECEIVE)) {
            DatagramReceiveLoop.receive(socket, () -> 640, packet -> {
                // Only the fourth datagram can be processed
                if (processed.incrementAndGet() != 4) {
                    throw new IllegalStateException("simulated processing failure");
                }
            }, logger, (pausedSocket, millis) -> pauses.add(millis));
        }

        assertEquals(5, processed.get());
        assertTrue(pauses.isEmpty(), "receiving was delayed: " + pauses);
        assertEquals(Arrays.asList(Level.WARN, Level.DEBUG, Level.DEBUG, Level.WARN), logLevels());
        for (ILoggingEvent event : appender.list) {
            assertEquals(event.getLevel() == Level.WARN, event.getThrowableProxy() != null, event.toString());
        }
    }

    @Test
    void interruptNeitherEndsLoopNorSkipsRetryDelay() throws Exception {
        AtomicInteger receives = new AtomicInteger();
        AtomicLong firstAttempt = new AtomicLong();
        AtomicLong retry = new AtomicLong();
        AtomicInteger processed = new AtomicInteger();
        try (DatagramSocket socket = new DatagramSocket((SocketAddress) null) {
            @Override
            public void receive(DatagramPacket packet) throws SocketException {
                switch (receives.incrementAndGet()) {
                    case 1:
                        // As done by the shutdown of the executor running the loop
                        Thread.currentThread().interrupt();
                        return;
                    case 2:
                        firstAttempt.set(System.nanoTime());
                        throw new SocketException("simulated transient receive failure");
                    default:
                        retry.set(System.nanoTime());
                        // Only the transport ends the loop, by closing the socket
                        close();
                        throw new SocketException("closed");
                }
            }
        }) {
            DatagramReceiveLoop.receive(socket, () -> 640, packet -> processed.incrementAndGet(), logger);
        }

        assertEquals(3, receives.get());
        assertEquals(1, processed.get());
        assertTrue(retry.get() - firstAttempt.get() >= TimeUnit.MILLISECONDS.toNanos(50));
        assertTrue(Thread.interrupted(), "interrupt was not preserved");
    }

    @Test
    void receiveRetriesTransientSocketFailureWithBackoff() throws Exception {
        AtomicInteger receives = new AtomicInteger();
        AtomicLong firstAttempt = new AtomicLong();
        AtomicLong retry = new AtomicLong();
        try (DatagramSocket socket = new DatagramSocket((SocketAddress) null) {
            @Override
            public void receive(DatagramPacket packet) throws SocketException {
                if (receives.incrementAndGet() == 1) {
                    firstAttempt.set(System.nanoTime());
                    throw new SocketException("simulated transient receive failure");
                }
                retry.set(System.nanoTime());
                close();
            }
        }) {
            DatagramReceiveLoop.receive(socket, () -> 640, packet -> {
            }, LoggerFactory.getLogger(DatagramReceiveLoopTest.class));
            assertEquals(2, receives.get());
            assertTrue(retry.get() - firstAttempt.get() >= TimeUnit.MILLISECONDS.toNanos(50));
            assertFalse(Thread.currentThread().isInterrupted());
        }
    }
}
