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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.reflect.Proxy;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.model.Constants;
import org.jupnp.transport.Router;
import org.jupnp.transport.spi.InitializationException;
import org.jupnp.transport.spi.NetworkAddressFactory;

/**
 * Tests for {@link MulticastReceiverImpl}.
 */
class MulticastReceiverImplTest {

    static class TestMulticastReceiver extends MulticastReceiverImpl {
        TestMulticastReceiver() throws Exception {
            super(new MulticastReceiverConfigurationImpl(Constants.IPV4_UPNP_MULTICAST_GROUP, 0));
        }

        int getLocalPort() {
            return socket.getLocalPort();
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
        NetworkAddressFactory networkAddressFactory = (NetworkAddressFactory) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] { NetworkAddressFactory.class },
                (proxy, method, args) -> "getLocalAddress".equals(method.getName()) ? loopback : null);
        NetworkInterface loopbackInterface = NetworkInterface.getByInetAddress(loopback);
        assumeTrue(loopbackInterface != null, "loopback interface required for this test");

        TestMulticastReceiver multicastReceiver = new TestMulticastReceiver();
        try {
            multicastReceiver.init(loopbackInterface, router, networkAddressFactory, new DatagramProcessorImpl());
        } catch (InitializationException e) {
            assumeTrue(false, "multicast on the loopback interface required for this test: " + e.getMessage());
        }
        Thread loop = new Thread(multicastReceiver, "multicast-receiver-test");
        loop.setUncaughtExceptionHandler((thread, throwable) -> {
            // the assertion below reports the failure
        });
        loop.start();

        // The receiver's socket is bound to the wildcard address, it gets unicast datagrams as well
        try (DatagramSocket sender = new DatagramSocket()) {
            byte[] search = "M-SEARCH * HTTP/1.1\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: ssdp:all\r\n\r\n"
                    .getBytes(StandardCharsets.US_ASCII);
            DatagramPacket packet = new DatagramPacket(search, search.length, loopback,
                    multicastReceiver.getLocalPort());
            sender.send(packet);
            sender.send(packet);

            assertTrue(secondDatagramReceived.await(5, TimeUnit.SECONDS),
                    "datagram after the failed one was not received");
        } finally {
            multicastReceiver.stop();
            loop.join(5000);
        }
    }
}
