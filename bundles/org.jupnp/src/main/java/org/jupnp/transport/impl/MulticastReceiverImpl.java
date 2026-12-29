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
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jupnp.model.message.IncomingDatagramMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.discovery.IncomingSearchRequest;
import org.jupnp.transport.Router;
import org.jupnp.transport.spi.DatagramProcessor;
import org.jupnp.transport.spi.InitializationException;
import org.jupnp.transport.spi.MulticastReceiver;
import org.jupnp.transport.spi.NetworkAddressFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Default implementation based on a UDP <code>MulticastSocket</code>.
 * <p>
 * Thread-safety is guaranteed through synchronization of methods of this service and
 * by the thread-safe underlying socket.
 * </p>
 * 
 * @author Christian Bauer
 */
public class MulticastReceiverImpl implements MulticastReceiver<MulticastReceiverConfigurationImpl> {

    private static final byte[] LIMITED_BROADCAST_ADDRESS = { (byte) 255, (byte) 255, (byte) 255, (byte) 255 };

    private final Logger logger = LoggerFactory.getLogger(MulticastReceiver.class);

    protected final MulticastReceiverConfigurationImpl configuration;

    protected Router router;
    protected NetworkAddressFactory networkAddressFactory;
    protected DatagramProcessor datagramProcessor;

    protected NetworkInterface multicastInterface;
    protected InetSocketAddress multicastAddress;
    protected MulticastSocket socket;

    // Receive unicast datagrams sent to the usable addresses of the interface which the main socket does not cover
    final Map<InetAddress, MulticastSocket> unicastSockets = new LinkedHashMap<>();

    // Receive datagrams sent to the broadcast addresses of the interface which the main socket does not cover
    final Map<InetAddress, MulticastSocket> broadcastSockets = new LinkedHashMap<>();

    public MulticastReceiverImpl(MulticastReceiverConfigurationImpl configuration) {
        this.configuration = configuration;
    }

    @Override
    public MulticastReceiverConfigurationImpl getConfiguration() {
        return configuration;
    }

    @Override
    public synchronized void init(NetworkInterface networkInterface, Router router,
            NetworkAddressFactory networkAddressFactory, DatagramProcessor datagramProcessor)
            throws InitializationException {

        this.router = router;
        this.networkAddressFactory = networkAddressFactory;
        this.datagramProcessor = datagramProcessor;
        this.multicastInterface = networkInterface;

        try {
            DatagramReceiveLoop.checkSize(getConfiguration().getMaxDatagramBytes());

            multicastAddress = new InetSocketAddress(configuration.getGroup(), configuration.getPort());

            socket = createSocket();
            socket.setReuseAddress(true);
            socket.setReceiveBufferSize(32768); // Keep a backlog of incoming datagrams if we are not fast enough

            logger.debug("Joining multicast group: {} on network interface: {}", multicastAddress,
                    multicastInterface.getDisplayName());
            socket.joinGroup(multicastAddress, multicastInterface);

            createUnicastSockets();
            createBroadcastSockets();

        } catch (Exception e) {
            stop();
            throw new InitializationException("Could not initialize " + getClass().getSimpleName() + ": " + e);
        }
    }

    /**
     * Creates the socket bound to the multicast group address, so only datagrams sent to the group are received.
     * <p>
     * A socket bound to the wildcard address also receives every unicast and broadcast datagram sent to the port, on
     * any address of any network interface of the host, including those the {@link NetworkAddressFactory} does not
     * consider usable: joining the group on a network interface only restricts the reception of multicast datagrams.
     * Unicast datagrams sent to the usable addresses of the network interface are received with additional sockets
     * bound to these addresses, and broadcast datagrams with sockets bound to the broadcast addresses.
     * </p>
     * <p>
     * Platforms that cannot bind to a multicast address can use a wildcard socket when no explicit interface
     * or address allowlist was configured. With an allowlist the socket is bound to a usable address of the network
     * interface instead, which on these platforms receives the datagrams sent to the group on this interface.
     * </p>
     * <p>
     * Whatever the socket is bound to, datagrams from a source which is not in the address family of the group are
     * ignored when they are received.
     * </p>
     */
    protected MulticastSocket createSocket() throws IOException {
        try {
            logger.debug("Creating socket (for receiving multicast datagrams) bound to group: {}", multicastAddress);
            return bindSocket(multicastAddress);
        } catch (SocketException e) {
            if (networkAddressFactory.hasNetworkAllowlist()) {
                List<InetAddress> addresses = getUsableInterfaceAddresses();
                if (addresses.isEmpty()) {
                    throw e;
                }
                logger.debug("Could not bind to multicast group, creating socket bound to interface address: {}:{}",
                        addresses.get(0), configuration.getPort(), e);
                return bindSocket(new InetSocketAddress(addresses.get(0), configuration.getPort()));
            }
            logger.debug("Could not bind to multicast group, creating wildcard socket on port: {}",
                    configuration.getPort(), e);
            return bindSocket(new InetSocketAddress(configuration.getPort()));
        }
    }

    /**
     * Address reuse has to be enabled before binding: one receiver is bound to the same group and port for each
     * network interface, and not every platform enables it when a socket is created already bound.
     */
    MulticastSocket bindSocket(InetSocketAddress address) throws IOException {
        MulticastSocket unboundSocket = createUnboundSocket();
        try {
            unboundSocket.setReuseAddress(true);
            unboundSocket.bind(address);
        } catch (IOException | RuntimeException e) {
            unboundSocket.close();
            throw e;
        }
        return unboundSocket;
    }

    MulticastSocket createUnboundSocket() throws IOException {
        return new MulticastSocket((SocketAddress) null);
    }

    /**
     * A socket bound to the group or to a single address does not receive unicast datagrams (searches) sent to the
     * other usable addresses of the network interface, a wildcard socket receives all of them.
     */
    private void createUnicastSockets() {
        InetAddress boundAddress = socket.getLocalAddress();
        if (boundAddress == null || boundAddress.isAnyLocalAddress()) {
            return;
        }
        for (InetAddress address : getUsableInterfaceAddresses()) {
            if (address.equals(boundAddress)) {
                continue;
            }
            try {
                logger.debug("Creating socket (for receiving unicast datagrams) bound to: {}:{}", address,
                        socket.getLocalPort());
                unicastSockets.put(address, bindSocket(new InetSocketAddress(address, socket.getLocalPort())));
            } catch (IOException e) {
                logger.warn("Unicast searches sent to {}:{} will not be received, could not bind socket: {}", address,
                        socket.getLocalPort(), e.toString());
            }
        }
    }

    /**
     * A socket bound to the group or to a single address does not receive datagrams sent to a broadcast address, a
     * wildcard socket receives all of them.
     * <p>
     * A socket bound to a broadcast address receives nothing but the datagrams sent to this address, so unicast
     * datagrams sent to addresses which are not usable are still not received. Not every platform can bind a socket to
     * each broadcast address: macOS can't bind to 255.255.255.255, so datagrams sent to it are not received there.
     * </p>
     */
    private void createBroadcastSockets() throws UnknownHostException {
        InetAddress boundAddress = socket.getLocalAddress();
        if (boundAddress == null || boundAddress.isAnyLocalAddress()) {
            return;
        }
        // TODO: UPNP VIOLATION: Sonos players also send their announcements to 255.255.255.255. These are the only
        // ones which arrive in networks that don't forward multicast datagrams reliably.
        Set<InetAddress> broadcastAddresses = new LinkedHashSet<>();
        for (InetAddress address : getUsableInterfaceAddresses()) {
            InetAddress broadcastAddress = networkAddressFactory.getBroadcastAddress(address);
            if (broadcastAddress == null) {
                continue;
            }
            broadcastAddresses.add(InetAddress.getByAddress(LIMITED_BROADCAST_ADDRESS));
            // The broadcast address is 0.0.0.0 when none is configured, binding to it creates a wildcard socket. With a
            // network prefix of 32 bits it can be the address itself, which has a socket already.
            if (!broadcastAddress.isAnyLocalAddress() && !broadcastAddress.equals(address)) {
                broadcastAddresses.add(broadcastAddress);
            }
        }
        for (InetAddress address : broadcastAddresses) {
            try {
                logger.debug("Creating socket (for receiving broadcast datagrams) bound to: {}:{}", address,
                        socket.getLocalPort());
                broadcastSockets.put(address, bindSocket(new InetSocketAddress(address, socket.getLocalPort())));
            } catch (IOException e) {
                logger.debug("Broadcasts sent to {}:{} will not be received, could not bind socket: {}", address,
                        socket.getLocalPort(), e.toString());
            }
        }
    }

    /**
     * @return Whether the address is in the subnet of a usable address of the network interface of this receiver.
     */
    private boolean isInUsableSubnet(InetAddress remoteAddress) {
        for (InetAddress address : getUsableInterfaceAddresses()) {
            Short prefix = networkAddressFactory.getAddressNetworkPrefixLength(address);
            if (prefix != null && NetworkAddressFactoryImpl.hasSamePrefix(remoteAddress.getAddress(),
                    address.getAddress(), prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return The bind addresses of the {@link NetworkAddressFactory} which belong to the network interface of this
     *         receiver and to the address family of the multicast group.
     */
    private List<InetAddress> getUsableInterfaceAddresses() {
        List<InetAddress> bindAddresses = new ArrayList<>();
        Iterator<InetAddress> it = networkAddressFactory.getBindAddresses();
        while (it.hasNext()) {
            bindAddresses.add(it.next());
        }
        boolean isIPv6 = multicastAddress.getAddress() instanceof Inet6Address;
        List<InetAddress> addresses = new ArrayList<>();
        for (InetAddress address : Collections.list(multicastInterface.getInetAddresses())) {
            if (address instanceof Inet6Address == isIPv6 && bindAddresses.contains(address)
                    && !addresses.contains(address)) {
                addresses.add(address);
            }
        }
        return addresses;
    }

    @Override
    public synchronized void stop() {
        for (MulticastSocket unicastSocket : unicastSockets.values()) {
            unicastSocket.close();
        }
        unicastSockets.clear();
        for (MulticastSocket broadcastSocket : broadcastSockets.values()) {
            broadcastSocket.close();
        }
        broadcastSockets.clear();
        if (socket != null && !socket.isClosed()) {
            try {
                logger.debug("Leaving multicast group");
                socket.leaveGroup(multicastAddress, multicastInterface);
                // Well this doesn't work and I have no idea why I get "java.net.SocketException: Can't assign requested
                // address"
            } catch (Exception e) {
                logger.debug("Could not leave multicast group", e);
            }
            // So... just close it and ignore the log messages
            socket.close();
        }
    }

    @Override
    public void run() {
        Map<InetAddress, MulticastSocket> startUnicastSockets;
        Map<InetAddress, MulticastSocket> startBroadcastSockets;
        synchronized (this) {
            startUnicastSockets = new LinkedHashMap<>(unicastSockets);
            startBroadcastSockets = new LinkedHashMap<>(broadcastSockets);
        }
        startUnicastSockets.forEach((address, unicastSocket) -> startReceiving(unicastSocket, address, false));
        startBroadcastSockets.forEach((address, broadcastSocket) -> startReceiving(broadcastSocket, address, true));
        receive(socket, null, false);
    }

    private void startReceiving(MulticastSocket receivingSocket, InetAddress boundAddress, boolean broadcast) {
        String type = broadcast ? "broadcast" : "unicast";
        // Not using the multicast receiver executor, its tasks never end and the size of the pool is limited
        Thread thread = new Thread(() -> {
            try {
                receive(receivingSocket, boundAddress, broadcast);
            } catch (RuntimeException e) {
                logger.warn("Stopped receiving {} datagrams on: {}", type, boundAddress, e);
                receivingSocket.close();
            }
        }, "jupnp-ssdp-" + type + "-receive");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * @param receivingSocket The socket to receive datagrams from, until it is closed.
     * @param boundAddress The address of a socket receiving only the datagrams sent to this unicast or broadcast
     *            address, or <code>null</code> for the main socket.
     * @param broadcast Whether the bound address is a broadcast address.
     */
    private void receive(MulticastSocket receivingSocket, InetAddress boundAddress, boolean broadcast) {

        logger.debug("Entering blocking receiving loop, listening for UDP datagrams on: {}",
                boundAddress != null ? boundAddress : receivingSocket.getLocalAddress());
        DatagramReceiveLoop.receive(receivingSocket, () -> getConfiguration().getMaxDatagramBytes(), datagram -> {
            boolean isIPv6 = multicastAddress.getAddress() instanceof Inet6Address;
            // A wildcard socket is a dual-stack socket on most platforms: next to the datagrams sent to the IPv4
            // group it receives the unicast datagrams sent to the IPv6 addresses of the host. They can't be
            // answered, the sockets for sending are bound to addresses of the address family of the group.
            if (datagram.getAddress() instanceof Inet6Address != isIPv6) {
                logger.debug("Ignoring UDP datagram received from: {}:{}, not in the address family of group: {}",
                        datagram.getAddress().getHostAddress(), datagram.getPort(), multicastAddress.getAddress());
                return;
            }

            // Broadcasts sent to 255.255.255.255 are received from all network interfaces of the host, including those
            // which are not usable
            if (broadcast && !isInUsableSubnet(datagram.getAddress())) {
                logger.debug("Ignoring UDP broadcast received from: {}:{}, not in a subnet of local interface: {}",
                        datagram.getAddress().getHostAddress(), datagram.getPort(),
                        multicastInterface.getDisplayName());
                return;
            }

            InetAddress receivedOnLocalAddress = boundAddress != null && !broadcast ? boundAddress
                    : networkAddressFactory.getLocalAddress(multicastInterface, isIPv6, datagram.getAddress());

            logger.debug("UDP datagram received from: {}:{} on local interface: {} and address: {}",
                    datagram.getAddress().getHostAddress(), datagram.getPort(), multicastInterface.getDisplayName(),
                    receivedOnLocalAddress.getHostAddress());

            IncomingDatagramMessage<?> message = datagramProcessor.read(receivedOnLocalAddress, datagram);
            // The address a unicast datagram was sent to is only known for a socket bound to this address
            router.received(boundAddress != null ? message : selectSearchAddress(message));
        }, logger);
    }

    @SuppressWarnings("unchecked")
    private IncomingDatagramMessage<?> selectSearchAddress(IncomingDatagramMessage<?> message) {
        if (!(message.getOperation() instanceof UpnpRequest)
                || ((UpnpRequest) message.getOperation()).getMethod() != UpnpRequest.Method.MSEARCH) {
            return message;
        }

        // A wildcard socket's multicast membership identifies the interface only for multicast
        // traffic. A unicast M-SEARCH indicates its intended target in HOST.
        IncomingSearchRequest search = new IncomingSearchRequest((IncomingDatagramMessage<UpnpRequest>) message);
        String target = search.getUnicastHost();
        if (target != null) {
            InetAddress address = networkAddressFactory.getUnicastSearchAddress(target, search.getSourceAddress());
            if (address != null && !address.equals(search.getLocalAddress())) {
                return new IncomingSearchRequest(search, address);
            }
        }
        return message;
    }
}
