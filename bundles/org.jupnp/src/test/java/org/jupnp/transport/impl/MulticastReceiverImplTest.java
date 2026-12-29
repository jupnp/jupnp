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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.BindException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketAddress;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.jupnp.model.message.IncomingDatagramMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.discovery.IncomingSearchRequest;
import org.jupnp.transport.Router;
import org.jupnp.transport.spi.InitializationException;

class MulticastReceiverImplTest {

    private static final String GROUP = "239.255.255.250";
    private static final String LIMITED_BROADCAST = "255.255.255.255";
    private static final String LOOPBACK_BROADCAST = "127.255.255.255";
    private static final int USABLE_ADDRESS_MX = 2;

    /**
     * Without a usable address on the interface there is nothing but the group to bind to which respects the
     * allowlist.
     */
    @Test
    void allowlistWithoutUsableInterfaceAddressRequiresGroupBinding() throws Exception {
        NetworkInterface loopbackInterface = loopbackInterface();
        NetworkAddressFactoryImpl addressFactory = addressFactory("configured-interface", loopbackInterface, null);
        assertTrue(addressFactory.hasNetworkAllowlist());

        MulticastReceiverConfigurationImpl configuration = new MulticastReceiverConfigurationImpl(GROUP, 0);
        SocketException groupBindFailure = new SocketException("Multicast group binding unavailable");
        MulticastReceiverImpl receiver = new MulticastReceiverImpl(configuration) {
            @Override
            MulticastSocket bindSocket(InetSocketAddress address) throws SocketException {
                if (address.getAddress().isMulticastAddress()) {
                    throw groupBindFailure;
                }
                throw new AssertionError("Bind requested for: " + address);
            }
        };
        receiver.networkAddressFactory = addressFactory;
        receiver.multicastInterface = loopbackInterface;
        receiver.multicastAddress = new InetSocketAddress(configuration.getGroup(), configuration.getPort());

        assertSame(groupBindFailure, assertThrows(SocketException.class, receiver::createSocket));
    }

    /**
     * A platform which can't bind a socket to a multicast address must not end up without any receiver, nor with a
     * wildcard socket, when an allowlist is configured.
     */
    @Test
    void allowlistFallsBackToInterfaceAddressWhenGroupBindingFails() throws Exception {
        NetworkInterface loopbackInterface = loopbackInterface();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        NetworkAddressFactoryImpl addressFactory = addressFactory("configured-interface", loopbackInterface, loopback);
        assertTrue(addressFactory.hasNetworkAllowlist());

        MulticastReceiverConfigurationImpl configuration = new MulticastReceiverConfigurationImpl(GROUP, 0);
        List<InetAddress> requested = new ArrayList<>();
        MulticastReceiverImpl receiver = new MulticastReceiverImpl(configuration) {
            @Override
            MulticastSocket bindSocket(InetSocketAddress address) throws IOException {
                requested.add(address.getAddress());
                if (address.getAddress().isMulticastAddress()) {
                    throw new BindException("Multicast group binding unavailable");
                }
                return super.bindSocket(address);
            }
        };
        receiver.networkAddressFactory = addressFactory;
        receiver.multicastInterface = loopbackInterface;
        receiver.multicastAddress = new InetSocketAddress(configuration.getGroup(), configuration.getPort());

        try (MulticastSocket socket = receiver.createSocket()) {
            assertEquals(Arrays.asList(configuration.getGroup(), loopback), requested);
            assertEquals(loopback, socket.getLocalAddress());
        }
    }

    @Test
    void addressReuseIsEnabledBeforeBinding() throws Exception {
        List<String> calls = new ArrayList<>();
        AtomicBoolean created = new AtomicBoolean();
        MulticastReceiverImpl receiver = new MulticastReceiverImpl(new MulticastReceiverConfigurationImpl(GROUP, 0)) {
            @Override
            MulticastSocket createUnboundSocket() throws IOException {
                MulticastSocket socket = new MulticastSocket((SocketAddress) null) {
                    @Override
                    public void setReuseAddress(boolean on) throws SocketException {
                        // Ignore what the constructor of the socket does
                        if (created.get()) {
                            calls.add("reuse " + on + (isBound() ? " bound" : " unbound"));
                        }
                        super.setReuseAddress(on);
                    }

                    @Override
                    public void bind(SocketAddress address) throws SocketException {
                        if (created.get()) {
                            calls.add("bind");
                        }
                        super.bind(address);
                    }
                };
                created.set(true);
                return socket;
            }
        };

        try (MulticastSocket socket = receiver.bindSocket(new InetSocketAddress("127.0.0.1", 0))) {
            assertEquals(Arrays.asList("reuse true unbound", "bind"), calls);
            assertTrue(socket.isBound());
        }
    }

    @Test
    void socketIsClosedWhenBindingFails() throws Exception {
        List<MulticastSocket> sockets = new ArrayList<>();
        BindException bindFailure = new BindException("Address already in use");
        MulticastReceiverImpl receiver = new MulticastReceiverImpl(new MulticastReceiverConfigurationImpl(GROUP, 0)) {
            @Override
            MulticastSocket createUnboundSocket() throws IOException {
                MulticastSocket socket = new MulticastSocket((SocketAddress) null) {
                    @Override
                    public void bind(SocketAddress address) throws SocketException {
                        if (!sockets.isEmpty()) {
                            throw bindFailure;
                        }
                        super.bind(address);
                    }
                };
                sockets.add(socket);
                return socket;
            }
        };

        assertSame(bindFailure,
                assertThrows(BindException.class, () -> receiver.bindSocket(new InetSocketAddress("127.0.0.1", 0))));
        assertEquals(1, sockets.size());
        assertTrue(sockets.get(0).isClosed());
    }

    /**
     * The socket bound to the group does not receive unicast searches. They have to be received on the usable
     * addresses of the interface, and only on these.
     */
    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "Windows can't bind a socket to a multicast address")
    void groupReceiverReceivesUnicastSearchOnUsableInterfaceAddressOnly() throws Exception {
        NetworkInterface loopbackInterface = loopbackInterface();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        NetworkAddressFactoryImpl addressFactory = addressFactory("configured-interface", loopbackInterface, loopback);
        MulticastReceiverImpl receiver = new MulticastReceiverImpl(new MulticastReceiverConfigurationImpl(GROUP, 0));
        BlockingQueue<IncomingDatagramMessage<UpnpRequest>> received = new LinkedBlockingQueue<>();
        init(receiver, loopbackInterface, received, addressFactory);
        MulticastSocket groupSocket = receiver.socket;
        List<MulticastSocket> unicastSockets = new ArrayList<>(receiver.unicastSockets.values());
        Thread worker = start(receiver);
        try {
            assertTrue(groupSocket.getLocalAddress().isMulticastAddress());
            assertEquals(Collections.singletonList(loopback), new ArrayList<>(receiver.unicastSockets.keySet()));
            assertEquals(loopback, unicastSockets.get(0).getLocalAddress());
            assertEquals(groupSocket.getLocalPort(), unicastSockets.get(0).getLocalPort());

            assertOnlyUsableAddressReceives(received, loopback, groupSocket.getLocalPort());
        } finally {
            receiver.stop();
        }
        assertStopped(worker, groupSocket, unicastSockets);
        assertTrue(receiver.unicastSockets.isEmpty());
    }

    /**
     * Same as above for a platform which can't bind a socket to a multicast address: the receiver bound to the
     * address of its interface instead still receives the unicast searches sent to this address, and only these.
     */
    @Test
    void allowlistFallbackReceiverReceivesUnicastSearchOnInterfaceAddressOnly() throws Exception {
        NetworkInterface loopbackInterface = loopbackInterface();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        NetworkAddressFactoryImpl addressFactory = addressFactory("configured-interface", loopbackInterface, loopback);
        MulticastReceiverImpl receiver = groupBindFailingReceiver();
        BlockingQueue<IncomingDatagramMessage<UpnpRequest>> received = new LinkedBlockingQueue<>();
        init(receiver, loopbackInterface, received, addressFactory);
        MulticastSocket socket = receiver.socket;
        Thread worker = start(receiver);
        try {
            assertEquals(loopback, socket.getLocalAddress());
            // The only usable address is covered by the main socket, a second socket would compete for its datagrams
            assertTrue(receiver.unicastSockets.isEmpty());

            assertOnlyUsableAddressReceives(received, loopback, socket.getLocalPort());
        } finally {
            receiver.stop();
        }
        assertStopped(worker, socket, Collections.emptyList());
    }

    /**
     * Without an allowlist a platform which can't bind a socket to a multicast address keeps the wildcard socket. It
     * receives the unicast searches for all addresses itself, a second socket would compete for its datagrams.
     */
    @Test
    void wildcardFallbackReceiverReceivesUnicastSearchForOtherBoundAddress() throws Exception {
        NetworkInterface loopbackInterface = loopbackInterface();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        InetAddress interfaceAddress = nonLoopbackAddress();
        assumeTrue(interfaceAddress != null, "a second interface with IPv4 is required");
        NetworkInterface networkInterface = NetworkInterface.getByInetAddress(interfaceAddress);
        NetworkAddressFactoryImpl addressFactory = new NetworkAddressFactoryImpl() {
            @Override
            protected void discoverNetworkInterfaces() {
                networkInterfaces.add(networkInterface);
                networkInterfaces.add(loopbackInterface);
            }

            @Override
            protected void discoverBindAddresses() {
                bindAddresses.add(interfaceAddress);
                bindAddresses.add(loopback);
            }
        };
        assumeTrue(!addressFactory.hasNetworkAllowlist(), "no allowlist must be configured by system properties");
        MulticastReceiverImpl receiver = groupBindFailingReceiver();
        BlockingQueue<IncomingDatagramMessage<UpnpRequest>> received = new LinkedBlockingQueue<>();
        init(receiver, networkInterface, received, addressFactory);
        MulticastSocket socket = receiver.socket;
        Thread worker = start(receiver);
        try {
            assertTrue(socket.getLocalAddress().isAnyLocalAddress());
            assertTrue(receiver.unicastSockets.isEmpty());
            assertTrue(receiver.broadcastSockets.isEmpty());

            sendSearch(loopback, socket.getLocalPort(), USABLE_ADDRESS_MX);
            IncomingDatagramMessage<UpnpRequest> search = received.poll(5, TimeUnit.SECONDS);
            assertNotNull(search, "The wildcard SSDP receiver should receive the search");
            assertEquals(loopback, search.getLocalAddress());
            assertNull(received.poll(), "The search must be received only once");
        } finally {
            receiver.stop();
        }
        assertStopped(worker, socket, Collections.emptyList());
    }

    /**
     * A wildcard socket is a dual-stack socket on most platforms, which also receives the unicast datagrams sent to
     * the IPv6 addresses of the host. Their source can't be answered with a socket bound to an IPv4 address.
     */
    @Test
    void wildcardFallbackReceiverIgnoresDatagramFromIPv6Source() throws Exception {
        NetworkInterface loopbackInterface = loopbackInterface();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        NetworkAddressFactoryImpl addressFactory = new NetworkAddressFactoryImpl() {
            @Override
            protected void discoverNetworkInterfaces() {
                networkInterfaces.add(loopbackInterface);
            }

            @Override
            protected void discoverBindAddresses() {
                bindAddresses.add(loopback);
            }
        };
        assumeTrue(!addressFactory.hasNetworkAllowlist(), "no allowlist must be configured by system properties");

        // Not every host has an IPv6 address to send from, so the source of the first datagram is replaced
        InetAddress ipv6Source = InetAddress.getByName("fe80::1");
        AtomicBoolean sourceReplaced = new AtomicBoolean();
        MulticastReceiverImpl receiver = new MulticastReceiverImpl(new MulticastReceiverConfigurationImpl(GROUP, 0)) {
            @Override
            MulticastSocket bindSocket(InetSocketAddress address) throws IOException {
                if (address.getAddress().isMulticastAddress()) {
                    throw new BindException("Multicast group binding unavailable");
                }
                return super.bindSocket(address);
            }

            @Override
            MulticastSocket createUnboundSocket() throws IOException {
                return new MulticastSocket((SocketAddress) null) {
                    @Override
                    public void receive(DatagramPacket datagram) throws IOException {
                        super.receive(datagram);
                        if (sourceReplaced.compareAndSet(false, true)) {
                            datagram.setAddress(ipv6Source);
                        }
                    }
                };
            }
        };
        BlockingQueue<IncomingDatagramMessage<UpnpRequest>> received = new LinkedBlockingQueue<>();
        init(receiver, loopbackInterface, received, addressFactory);
        MulticastSocket socket = receiver.socket;
        Thread worker = start(receiver);
        try {
            assertTrue(socket.getLocalAddress().isAnyLocalAddress());

            sendSearch(loopback, socket.getLocalPort(), USABLE_ADDRESS_MX + 1);
            sendSearch(loopback, socket.getLocalPort(), USABLE_ADDRESS_MX);

            IncomingDatagramMessage<UpnpRequest> search = received.poll(5, TimeUnit.SECONDS);
            assertNotNull(search, "The wildcard SSDP receiver should receive the search from the IPv4 source");
            assertTrue(sourceReplaced.get());
            assertEquals(USABLE_ADDRESS_MX, new IncomingSearchRequest(search).getMX(),
                    "The search from the IPv6 source must be ignored");
            assertEquals(loopback, search.getSourceAddress());
            assertNull(received.poll(), "The search must be received only once");
        } finally {
            receiver.stop();
        }
        assertStopped(worker, socket, Collections.emptyList());
    }

    /**
     * The socket bound to the group does not receive broadcasts, they have to be received with a separate socket.
     */
    @Test
    @EnabledOnOs(value = OS.LINUX, disabledReason = "Only Linux has a broadcast address on the loopback interface")
    void groupReceiverReceivesBroadcast() throws Exception {
        NetworkInterface loopbackInterface = loopbackInterface();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        InetAddress broadcast = InetAddress.getByName(LOOPBACK_BROADCAST);
        MulticastReceiverImpl receiver = new MulticastReceiverImpl(new MulticastReceiverConfigurationImpl(GROUP, 0));
        BlockingQueue<IncomingDatagramMessage<UpnpRequest>> received = new LinkedBlockingQueue<>();
        init(receiver, loopbackInterface, received, addressFactory(null, loopbackInterface, loopback, broadcast));
        MulticastSocket groupSocket = receiver.socket;
        List<MulticastSocket> broadcastSockets = new ArrayList<>(receiver.broadcastSockets.values());
        Thread worker = start(receiver);
        try {
            assertTrue(groupSocket.getLocalAddress().isMulticastAddress());
            assertEquals(Arrays.asList(InetAddress.getByName(LIMITED_BROADCAST), broadcast),
                    new ArrayList<>(receiver.broadcastSockets.keySet()));

            sendSearch(broadcast, groupSocket.getLocalPort(), USABLE_ADDRESS_MX);
            IncomingDatagramMessage<UpnpRequest> search = received.poll(5, TimeUnit.SECONDS);
            assertNotNull(search, "The SSDP receiver should receive the broadcast");
            assertEquals(loopback, search.getLocalAddress());
            assertNull(received.poll(), "The broadcast must be received only once");
        } finally {
            receiver.stop();
        }
        assertStopped(worker, groupSocket, broadcastSockets);
        assertTrue(receiver.broadcastSockets.isEmpty());
    }

    /**
     * A socket bound to 255.255.255.255 receives the broadcasts from all interfaces of the host, also from those
     * which are not usable.
     */
    @Test
    void broadcastFromOtherSubnetIsIgnored() throws Exception {
        NetworkInterface loopbackInterface = loopbackInterface();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        InetAddress limitedBroadcast = InetAddress.getByName(LIMITED_BROADCAST);

        // The source of the first datagram is replaced, as there is no other subnet to send from
        InetAddress otherSource = InetAddress.getByName("203.0.113.5");
        AtomicBoolean sourceReplaced = new AtomicBoolean();
        MulticastReceiverImpl receiver = new MulticastReceiverImpl(new MulticastReceiverConfigurationImpl(GROUP, 0)) {
            @Override
            MulticastSocket bindSocket(InetSocketAddress address) throws IOException {
                // Not every platform can bind to a broadcast address
                return super.bindSocket(
                        isBroadcast(address.getAddress()) ? new InetSocketAddress(loopback, 0) : address);
            }

            @Override
            MulticastSocket createUnboundSocket() throws IOException {
                return new MulticastSocket((SocketAddress) null) {
                    @Override
                    public void receive(DatagramPacket datagram) throws IOException {
                        super.receive(datagram);
                        if (sourceReplaced.compareAndSet(false, true)) {
                            datagram.setAddress(otherSource);
                        }
                    }
                };
            }
        };
        BlockingQueue<IncomingDatagramMessage<UpnpRequest>> received = new LinkedBlockingQueue<>();
        init(receiver, loopbackInterface, received, addressFactory("configured-interface", loopbackInterface, loopback,
                InetAddress.getByName(LOOPBACK_BROADCAST)));
        MulticastSocket socket = receiver.socket;
        List<MulticastSocket> broadcastSockets = new ArrayList<>(receiver.broadcastSockets.values());
        Thread worker = start(receiver);
        try {
            int port = receiver.broadcastSockets.get(limitedBroadcast).getLocalPort();
            sendSearch(loopback, port, USABLE_ADDRESS_MX + 1);
            sendSearch(loopback, port, USABLE_ADDRESS_MX);

            IncomingDatagramMessage<UpnpRequest> search = received.poll(5, TimeUnit.SECONDS);
            assertNotNull(search, "The SSDP receiver should receive the broadcast from the subnet of its interface");
            assertTrue(sourceReplaced.get());
            assertEquals(USABLE_ADDRESS_MX, new IncomingSearchRequest(search).getMX(),
                    "The broadcast from another subnet must be ignored");
            assertEquals(loopback, search.getLocalAddress());
            assertNull(received.poll(), "The broadcast must be received only once");
        } finally {
            receiver.stop();
        }
        assertStopped(worker, socket, broadcastSockets);
        assertTrue(receiver.broadcastSockets.isEmpty());
    }

    /**
     * The broadcast address of an interface without a configured one is 0.0.0.0. A socket bound to it is a wildcard
     * socket, which receives the unicast datagrams sent to all addresses of the host.
     */
    @Test
    void unspecifiedBroadcastAddressDoesNotCreateWildcardSocket() throws Exception {
        NetworkInterface loopbackInterface = loopbackInterface();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        List<InetAddress> requested = new ArrayList<>();
        MulticastReceiverImpl receiver = new MulticastReceiverImpl(new MulticastReceiverConfigurationImpl(GROUP, 0)) {
            @Override
            MulticastSocket bindSocket(InetSocketAddress address) throws IOException {
                requested.add(address.getAddress());
                return super.bindSocket(
                        isBroadcast(address.getAddress()) ? new InetSocketAddress(loopback, 0) : address);
            }
        };
        try {
            init(receiver, loopbackInterface, new LinkedBlockingQueue<>(), addressFactory("configured-interface",
                    loopbackInterface, loopback, InetAddress.getByName("0.0.0.0")));
            assertEquals(Collections.singleton(InetAddress.getByName(LIMITED_BROADCAST)),
                    receiver.broadcastSockets.keySet());
            assertFalse(requested.contains(InetAddress.getByName("0.0.0.0")));
        } finally {
            receiver.stop();
        }
    }

    /**
     * Not every platform can bind a socket to a broadcast address, this must not prevent the reception of all others.
     */
    @Test
    void receiverStartsWhenBroadcastBindingFails() throws Exception {
        NetworkInterface loopbackInterface = loopbackInterface();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        List<InetAddress> failed = new ArrayList<>();
        MulticastReceiverImpl receiver = new MulticastReceiverImpl(new MulticastReceiverConfigurationImpl(GROUP, 0)) {
            @Override
            MulticastSocket bindSocket(InetSocketAddress address) throws IOException {
                if (isBroadcast(address.getAddress())) {
                    failed.add(address.getAddress());
                    throw new BindException("Broadcast address binding unavailable");
                }
                return super.bindSocket(address);
            }
        };
        InetAddress broadcast = InetAddress.getByName(LOOPBACK_BROADCAST);
        BlockingQueue<IncomingDatagramMessage<UpnpRequest>> received = new LinkedBlockingQueue<>();
        init(receiver, loopbackInterface, received,
                addressFactory("configured-interface", loopbackInterface, loopback, broadcast));
        MulticastSocket socket = receiver.socket;
        Thread worker = start(receiver);
        try {
            assertEquals(Arrays.asList(InetAddress.getByName(LIMITED_BROADCAST), broadcast), failed);
            assertTrue(receiver.broadcastSockets.isEmpty());

            sendSearch(loopback, socket.getLocalPort(), USABLE_ADDRESS_MX);
            assertNotNull(received.poll(5, TimeUnit.SECONDS), "The SSDP receiver should receive the unicast search");
        } finally {
            receiver.stop();
        }
        assertStopped(worker, socket, Collections.emptyList());
    }

    /**
     * Nothing restarts the receiving loop, so a failure while one datagram is handled (here an Error, as thrown by
     * any allocation while the heap is exhausted for a moment) must not end the reception of the next datagrams.
     */
    @Test
    void receivingLoopSurvivesErrorWhileHandlingDatagram() throws Exception {
        NetworkInterface loopbackInterface = loopbackInterface();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        NetworkAddressFactoryImpl addressFactory = addressFactory("configured-interface", loopbackInterface, loopback);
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

        // Bound to the address of the interface, the main socket receives the unicast datagrams on every platform
        MulticastReceiverImpl receiver = groupBindFailingReceiver();
        try {
            receiver.init(loopbackInterface, router, addressFactory, new DatagramProcessorImpl());
        } catch (InitializationException e) {
            assumeTrue(false, "multicast on the loopback interface required for this test: " + e.getMessage());
        }
        Thread loop = new Thread(receiver, "multicast-receiver-test");
        loop.setUncaughtExceptionHandler((thread, throwable) -> {
            // the assertion below reports the failure
        });
        loop.start();

        try {
            sendSearch(loopback, receiver.socket.getLocalPort(), USABLE_ADDRESS_MX);
            sendSearch(loopback, receiver.socket.getLocalPort(), USABLE_ADDRESS_MX);

            assertTrue(secondDatagramReceived.await(5, TimeUnit.SECONDS),
                    "datagram after the failed one was not received");
        } finally {
            receiver.stop();
            loop.join(5000);
        }
    }

    /**
     * Sends a search to an address of another interface, which is not usable, and then one to the usable address. A
     * socket receiving both receives them in this order.
     */
    private static void assertOnlyUsableAddressReceives(BlockingQueue<IncomingDatagramMessage<UpnpRequest>> received,
            InetAddress usableAddress, int port) throws Exception {
        InetAddress otherAddress = nonLoopbackAddress();
        if (otherAddress != null) {
            sendSearch(otherAddress, port, USABLE_ADDRESS_MX + 1);
        }
        sendSearch(usableAddress, port, USABLE_ADDRESS_MX);

        IncomingDatagramMessage<UpnpRequest> search = received.poll(5, TimeUnit.SECONDS);
        assertNotNull(search, "The SSDP receiver should receive the search sent to its usable address");
        assertEquals(UpnpRequest.Method.MSEARCH, search.getOperation().getMethod());
        assertEquals(USABLE_ADDRESS_MX, new IncomingSearchRequest(search).getMX(),
                "The search sent to the address of another interface must not be received");
        assertEquals(usableAddress, search.getLocalAddress());
        assertNull(received.poll(), "The search must be received only once");
    }

    private static void init(MulticastReceiverImpl receiver, NetworkInterface networkInterface,
            BlockingQueue<IncomingDatagramMessage<UpnpRequest>> received, NetworkAddressFactoryImpl addressFactory) {
        try {
            receiver.init(networkInterface, router(received), addressFactory, new DatagramProcessorImpl());
        } catch (InitializationException e) {
            assumeTrue(false,
                    "joining the multicast group on " + networkInterface.getName() + " is required: " + e.getMessage());
        }
    }

    private static void sendSearch(InetAddress target, int port, int mx) throws IOException {
        try (DatagramSocket client = new DatagramSocket()) {
            String search = "M-SEARCH * HTTP/1.1\r\nHOST: " + target.getHostAddress() + ":" + port
                    + "\r\nMAN: \"ssdp:discover\"\r\nMX: " + mx + "\r\nST: upnp:rootdevice\r\n\r\n";
            byte[] bytes = search.getBytes(StandardCharsets.US_ASCII);
            client.send(new DatagramPacket(bytes, bytes.length, target, port));
        }
    }

    private static boolean isBroadcast(InetAddress address) {
        return LIMITED_BROADCAST.equals(address.getHostAddress())
                || LOOPBACK_BROADCAST.equals(address.getHostAddress());
    }

    private static void assertStopped(Thread worker, MulticastSocket socket, List<MulticastSocket> otherSockets)
            throws InterruptedException {
        assertTrue(socket.isClosed());
        for (MulticastSocket otherSocket : otherSockets) {
            assertTrue(otherSocket.isClosed());
        }
        worker.join(TimeUnit.SECONDS.toMillis(10));
        assertFalse(worker.isAlive());
    }

    private static Thread start(MulticastReceiverImpl receiver) {
        Thread worker = new Thread(receiver, "SSDP test receiver");
        worker.setDaemon(true);
        worker.start();
        return worker;
    }

    private static MulticastReceiverImpl groupBindFailingReceiver() throws Exception {
        return new MulticastReceiverImpl(new MulticastReceiverConfigurationImpl(GROUP, 0)) {
            @Override
            MulticastSocket bindSocket(InetSocketAddress address) throws IOException {
                if (address.getAddress().isMulticastAddress()) {
                    throw new BindException("Multicast group binding unavailable");
                }
                return super.bindSocket(address);
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static Router router(BlockingQueue<IncomingDatagramMessage<UpnpRequest>> received) {
        return (Router) Proxy.newProxyInstance(MulticastReceiverImplTest.class.getClassLoader(),
                new Class<?>[] { Router.class }, (proxy, method, args) -> {
                    if ("received".equals(method.getName()) && args[0] instanceof IncomingDatagramMessage) {
                        received.add((IncomingDatagramMessage<UpnpRequest>) args[0]);
                    }
                    return null;
                });
    }

    /**
     * @param interfaces The interface allowlist, or <code>null</code> for none.
     * @param bindAddress The only usable address, or <code>null</code> for none.
     */
    private static NetworkAddressFactoryImpl addressFactory(String interfaces, NetworkInterface networkInterface,
            InetAddress bindAddress) {
        return addressFactory(interfaces, networkInterface, bindAddress, null);
    }

    private static NetworkAddressFactoryImpl addressFactory(String interfaces, NetworkInterface networkInterface,
            InetAddress bindAddress, InetAddress broadcastAddress) {
        return new NetworkAddressFactoryImpl(0, 0, interfaces) {
            @Override
            public InetAddress getBroadcastAddress(InetAddress inetAddress) {
                return broadcastAddress;
            }

            @Override
            protected boolean requiresNetworkInterface() {
                return false;
            }

            @Override
            protected void discoverNetworkInterfaces() {
                networkInterfaces.add(networkInterface);
            }

            @Override
            protected void discoverBindAddresses() {
                if (bindAddress != null) {
                    bindAddresses.add(bindAddress);
                }
            }
        };
    }

    private static NetworkInterface loopbackInterface() throws Exception {
        NetworkInterface networkInterface = NetworkInterface.getByInetAddress(InetAddress.getByName("127.0.0.1"));
        assumeTrue(networkInterface != null, "IPv4 loopback interface is required");
        return networkInterface;
    }

    private static InetAddress nonLoopbackAddress() throws SocketException {
        for (NetworkInterface networkInterface : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!networkInterface.isLoopback() && networkInterface.isUp() && networkInterface.supportsMulticast()) {
                for (InetAddress address : Collections.list(networkInterface.getInetAddresses())) {
                    if (address instanceof Inet4Address) {
                        return address;
                    }
                }
            }
        }
        return null;
    }
}
