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

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;

import org.jupnp.model.UnsupportedDataException;
import org.slf4j.Logger;

/** Shared receive and recovery behavior for unicast and multicast UDP sockets. */
final class DatagramReceiveLoop {

    static final long RETRY_DELAY_MILLIS = 100;
    static final long MAX_RETRY_DELAY_MILLIS = 5000;

    private DatagramReceiveLoop() {
    }

    static void checkSize(int size) {
        if (size <= 0) {
            throw new IllegalArgumentException("Maximum datagram size must be positive");
        }
    }

    /**
     * Receives datagrams until the socket is closed.
     * <p>
     * The transport owning the socket ends the loop by closing the socket in its <code>stop()</code> method. An
     * interrupt does not end the loop: on shutdown the executor of the loop is typically stopped before the transport,
     * which still has to send its queued datagrams with this socket.
     * </p>
     */
    static void receive(DatagramSocket socket, IntSupplier maxBytes, DatagramConsumer consumer, Logger logger) {
        receive(socket, maxBytes, consumer, logger, DatagramReceiveLoop::pause);
    }

    static void receive(DatagramSocket socket, IntSupplier maxBytes, DatagramConsumer consumer, Logger logger,
            RetryPause retryPause) {
        int receiveFailures = 0;
        boolean processingFailed = false;
        try {
            while (!socket.isClosed()) {
                DatagramPacket datagram;
                try {
                    int size = maxBytes.getAsInt();
                    checkSize(size);
                    byte[] buffer = new byte[size];
                    datagram = new DatagramPacket(buffer, buffer.length);
                    socket.receive(datagram);
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    if (socket.isClosed()) {
                        break;
                    }
                    long delay = retryDelayMillis(receiveFailures);
                    try {
                        if (receiveFailures == 0) {
                            logger.warn("Receiving datagram failed, retrying in {} milliseconds", delay, e);
                        } else {
                            logger.debug("Receiving datagram failed again, retrying in {} milliseconds: {}", delay,
                                    e.toString());
                        }
                    } catch (OutOfMemoryError ignored) {
                        // Logging can also fail under memory pressure.
                    }
                    receiveFailures++;
                    // Failures before receive() returns can otherwise spin without waiting for input.
                    retryPause.pause(socket, delay);
                    continue;
                }

                if (receiveFailures > 0) {
                    try {
                        logger.info("Receiving datagrams recovered after {} failed attempt(s)", receiveFailures);
                    } catch (OutOfMemoryError ignored) {
                        // Logging can also fail under memory pressure.
                    }
                    receiveFailures = 0;
                }

                // A datagram that can't be processed must not delay receiving the next one, the receive buffer
                // of the socket would overflow.
                try {
                    try {
                        consumer.accept(datagram);
                        processingFailed = false;
                    } catch (UnsupportedDataException e) {
                        logger.info("Could not read datagram: {}", e.getMessage());
                    }
                } catch (RuntimeException | OutOfMemoryError e) {
                    try {
                        if (!processingFailed) {
                            logger.warn("Processing received datagram failed", e);
                        } else {
                            logger.debug("Processing received datagram failed again: {}", e.toString());
                        }
                    } catch (OutOfMemoryError ignored) {
                        // Logging can also fail under memory pressure.
                    }
                    processingFailed = true;
                }
            }
        } finally {
            socket.close();
        }
    }

    /**
     * @param previousFailures the number of consecutive failures before the current one
     * @return the time to wait before the next attempt, doubled with each consecutive failure up to
     *         {@link #MAX_RETRY_DELAY_MILLIS}
     */
    static long retryDelayMillis(int previousFailures) {
        long delay = RETRY_DELAY_MILLIS;
        for (int i = 0; i < previousFailures && delay < MAX_RETRY_DELAY_MILLIS; i++) {
            delay *= 2;
        }
        return Math.min(delay, MAX_RETRY_DELAY_MILLIS);
    }

    /**
     * Waits for the given time or until the socket is closed. An interrupt doesn't shorten the wait, as the loop
     * would spin otherwise, it is restored for the caller.
     */
    private static void pause(DatagramSocket socket, long millis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        boolean interrupted = false;
        try {
            long remaining;
            while (!socket.isClosed() && (remaining = deadline - System.nanoTime()) > 0) {
                try {
                    // The wait is split to notice soon that the transport closed the socket.
                    TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(RETRY_DELAY_MILLIS)));
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @FunctionalInterface
    interface DatagramConsumer {
        void accept(DatagramPacket datagram) throws UnsupportedDataException;
    }

    @FunctionalInterface
    interface RetryPause {
        void pause(DatagramSocket socket, long millis);
    }
}
