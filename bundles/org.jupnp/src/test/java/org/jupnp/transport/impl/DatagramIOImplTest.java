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

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.model.Location;
import org.jupnp.model.NetworkAddress;
import org.jupnp.model.message.discovery.OutgoingNotificationRequestRootDevice;
import org.jupnp.model.types.NotificationSubtype;
import org.jupnp.transport.Router;

class DatagramIOImplTest {

    @Test
    void keepsSubsequentDatagramsQueuedWhileOneSendIsWaiting() throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        CountDownLatch firstSend = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BlockingQueue<Integer> sent = new LinkedBlockingQueue<>();
        DatagramIOImpl io = new DatagramIOImpl(new DatagramIOConfigurationImpl()) {
            @Override
            void sendPacket(MulticastSocket socket, DatagramPacket packet) {
                int value = packet.getData()[packet.getOffset()];
                if (value == 1) {
                    firstSend.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                sent.add(value);
            }
        };
        io.init(loopback, 0, null, null);
        try {
            io.send(new DatagramPacket(new byte[] { 1 }, 1, loopback, 1900));
            assertTrue(firstSend.await(2, TimeUnit.SECONDS));

            byte[] reused = { 0, 2 };
            DatagramPacket next = new DatagramPacket(reused, 1, 1, loopback, 1900);
            assertTimeoutPreemptively(Duration.ofSeconds(1), () -> io.send(next));
            reused[1] = 3;
            release.countDown();

            assertEquals(1, sent.poll(2, TimeUnit.SECONDS));
            assertEquals(2, sent.poll(2, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            io.stop();
        }
    }

    @Test
    void keepsSpaceForDepartureAnnouncementsWhenRegularSendsAreFull() throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        CountDownLatch firstSend = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch sentByebye = new CountDownLatch(1);
        CountDownLatch dispatchedByebye = new CountDownLatch(1);
        DatagramIOImpl io = new DatagramIOImpl(new DatagramIOConfigurationImpl()) {
            @Override
            public synchronized void send(DatagramPacket packet) {
                if (isByebye(packet)) {
                    dispatchedByebye.countDown();
                }
                super.send(packet);
            }

            @Override
            void sendPacket(MulticastSocket socket, DatagramPacket packet) {
                firstSend.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (isByebye(packet)) {
                    sentByebye.countDown();
                }
            }
        };
        io.init(loopback, 0, null, new DatagramProcessorImpl());
        try {
            DatagramPacket ordinary = new DatagramPacket(new byte[] { 1 }, 1, loopback, 1900);
            io.send(ordinary);
            assertTrue(firstSend.await(2, TimeUnit.SECONDS));
            for (int i = 0; i < 300; i++) {
                io.send(ordinary);
            }
            io.send(new OutgoingNotificationRequestRootDevice(new Location(new NetworkAddress(loopback, 8080), "/desc"),
                    SampleData.createLocalDevice(), NotificationSubtype.BYEBYE));

            assertEquals(0L, dispatchedByebye.getCount());
            release.countDown();
            assertTrue(sentByebye.await(2, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            io.stop();
        }
    }

    private static boolean isByebye(DatagramPacket packet) {
        return new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8)
                .contains("ssdp:byebye");
    }

    static class TestDatagramIO extends DatagramIOImpl {
        TestDatagramIO() {
            super(new DatagramIOConfigurationImpl());
        }

        int getLocalPort() {
            return socket.getLocalPort();
        }

        boolean isSocketClosed() {
            return socket.isClosed();
        }
    }

    /**
     * Nothing restarts the receiving loop, so a failure while one datagram is handled (here an Error, as thrown by
     * any allocation while the heap is exhausted for a moment) must not end the reception of the next datagrams.
     */
    @Test
    void receivingLoopSurvivesErrorWhileHandlingDatagram() throws Exception {
        AtomicInteger received = new AtomicInteger();
        CountDownLatch secondDatagramReceived = new CountDownLatch(1);
        Router router = (Router) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Router.class },
                (proxy, method, args) -> {
                    if ("received".equals(method.getName())) {
                        if (received.incrementAndGet() == 1) {
                            throw new OutOfMemoryError("Java heap space (simulated)");
                        }
                        secondDatagramReceived.countDown();
                    }
                    return null;
                });

        InetAddress loopback = InetAddress.getLoopbackAddress();
        TestDatagramIO datagramIO = new TestDatagramIO();
        datagramIO.init(loopback, 0, router, new DatagramProcessorImpl());
        Thread loop = new Thread(datagramIO, "datagram-io-test");
        loop.setUncaughtExceptionHandler((thread, throwable) -> {
            // the assertion below reports the failure
        });
        loop.start();

        try (DatagramSocket sender = new DatagramSocket()) {
            byte[] search = "M-SEARCH * HTTP/1.1\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: ssdp:all\r\n\r\n"
                    .getBytes(StandardCharsets.US_ASCII);
            DatagramPacket packet = new DatagramPacket(search, search.length, loopback, datagramIO.getLocalPort());
            sender.send(packet);
            sender.send(packet);

            assertTrue(secondDatagramReceived.await(5, TimeUnit.SECONDS),
                    "datagram after the failed one was not received");
        } finally {
            datagramIO.stop();
            loop.join(5000);
        }
    }

    /**
     * On shutdown the executor of the receiving loop is stopped, interrupting its threads, before the router stops
     * the transports. The loop must leave the socket to {@link DatagramIOImpl#stop()}, which first waits for the
     * queued departure announcements to be sent with this socket.
     */
    @Test
    void interruptedReceivingLoopLeavesSocketOpenForQueuedDepartureAnnouncement() throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        Semaphore received = new Semaphore(0);
        Router router = (Router) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Router.class },
                (proxy, method, args) -> {
                    if ("received".equals(method.getName())) {
                        received.release();
                    }
                    return null;
                });
        CountDownLatch firstSend = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BlockingQueue<Boolean> byebyeSentOnOpenSocket = new LinkedBlockingQueue<>();
        TestDatagramIO datagramIO = new TestDatagramIO() {
            @Override
            void sendPacket(MulticastSocket socket, DatagramPacket packet) {
                firstSend.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (isByebye(packet)) {
                    byebyeSentOnOpenSocket.add(!socket.isClosed());
                }
            }
        };
        datagramIO.init(loopback, 0, router, new DatagramProcessorImpl());
        Thread loop = new Thread(datagramIO, "datagram-io-test");
        loop.start();

        try (DatagramSocket sender = new DatagramSocket()) {
            // The departure announcement stays queued behind a send that is still in progress
            datagramIO.send(new DatagramPacket(new byte[] { 1 }, 1, loopback, 1900));
            assertTrue(firstSend.await(2, TimeUnit.SECONDS));
            datagramIO.send(
                    new OutgoingNotificationRequestRootDevice(new Location(new NetworkAddress(loopback, 8080), "/desc"),
                            SampleData.createLocalDevice(), NotificationSubtype.BYEBYE));

            loop.interrupt();

            // The loop gets to see the interrupt after the first datagram, the second one shows it went on
            byte[] search = "M-SEARCH * HTTP/1.1\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: ssdp:all\r\n\r\n"
                    .getBytes(StandardCharsets.US_ASCII);
            DatagramPacket packet = new DatagramPacket(search, search.length, loopback, datagramIO.getLocalPort());
            sender.send(packet);
            assertTrue(received.tryAcquire(5, TimeUnit.SECONDS), "datagram after the interrupt was not received");
            sender.send(packet);
            assertTrue(received.tryAcquire(5, TimeUnit.SECONDS), "interrupt ended the receiving loop");
            assertFalse(datagramIO.isSocketClosed(), "socket was closed before the transport was stopped");

            release.countDown();
            assertEquals(Boolean.TRUE, byebyeSentOnOpenSocket.poll(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            datagramIO.stop();
            loop.join(5000);
        }
        assertFalse(loop.isAlive(), "stopping the transport did not end the receiving loop");
        assertTrue(datagramIO.isSocketClosed());
    }
}
