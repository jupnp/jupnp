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

import java.net.BindException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import org.jupnp.UpnpServiceConfiguration;
import org.jupnp.model.NetworkAddress;
import org.jupnp.model.message.IncomingDatagramMessage;
import org.jupnp.model.message.OutgoingDatagramMessage;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.protocol.ProtocolCreationException;
import org.jupnp.protocol.ProtocolFactory;
import org.jupnp.protocol.ReceivingAsync;
import org.jupnp.transport.spi.DatagramIO;
import org.jupnp.transport.spi.InitializationException;
import org.jupnp.transport.spi.MulticastReceiver;
import org.jupnp.transport.spi.NetworkAddressFactory;
import org.jupnp.transport.spi.NoNetworkException;
import org.jupnp.transport.spi.StreamClient;
import org.jupnp.transport.spi.StreamClientConfiguration;
import org.jupnp.transport.spi.StreamServer;
import org.jupnp.transport.spi.UpnpStream;
import org.jupnp.util.Exceptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Default implementation of network message router.
 * <p>
 * Initializes and starts listening for data on the network when enabled.
 * </p>
 *
 * @author Christian Bauer
 * @author Kai Kreuzer - added multicast response port
 */
public class RouterImpl implements Router {

    private final Logger logger = LoggerFactory.getLogger(Router.class);

    protected UpnpServiceConfiguration configuration;
    protected ProtocolFactory protocolFactory;

    protected volatile boolean enabled;
    protected ReentrantReadWriteLock routerLock = new ReentrantReadWriteLock(true);
    protected Lock readLock = routerLock.readLock();
    protected Lock writeLock = routerLock.writeLock();

    // These are created/destroyed when the router is enabled/disabled
    protected NetworkAddressFactory networkAddressFactory;
    protected StreamClient streamClient;
    protected final Map<NetworkInterface, MulticastReceiver> multicastReceivers = new HashMap<>();
    protected final Map<InetAddress, DatagramIO> datagramIOs = new HashMap<>();
    protected final Map<InetAddress, StreamServer> streamServers = new HashMap<>();

    protected RouterImpl() {
    }

    /**
     * @param configuration The configuration used by this router.
     * @param protocolFactory The protocol factory used by this router.
     */
    public RouterImpl(UpnpServiceConfiguration configuration, ProtocolFactory protocolFactory) {
        this.configuration = configuration;
        this.protocolFactory = protocolFactory;
    }

    public boolean enable(EnableRouter event) throws RouterException {
        return enable();
    }

    public boolean disable(DisableRouter event) throws RouterException {
        return disable();
    }

    @Override
    public UpnpServiceConfiguration getConfiguration() {
        return configuration;
    }

    @Override
    public ProtocolFactory getProtocolFactory() {
        return protocolFactory;
    }

    /**
     * Initializes listening services: First an instance of {@link org.jupnp.transport.spi.MulticastReceiver}
     * is bound to each network interface. Then an instance of {@link org.jupnp.transport.spi.DatagramIO} and
     * {@link org.jupnp.transport.spi.StreamServer} is bound to each bind address returned by the network
     * address factory, respectively. There is only one instance of
     * {@link org.jupnp.transport.spi.StreamClient} created and managed by this router.
     */
    @Override
    public boolean enable() throws RouterException {
        lock(writeLock);
        try {
            if (!enabled) {
                try {
                    logger.debug("Starting networking services...");
                    networkAddressFactory = getConfiguration().createNetworkAddressFactory();

                    startInterfaceBasedTransports(networkAddressFactory.getNetworkInterfaces());
                    startAddressBasedTransports(networkAddressFactory.getBindAddresses());

                    // The transports possibly removed some unusable network interfaces/addresses
                    if (!networkAddressFactory.hasUsableNetwork()) {
                        throw new NoNetworkException(
                                "No usable network interface and/or addresses available, check the log for errors.");
                    }

                    // Start the HTTP client last, we don't even have to try if there is no network
                    streamClient = getConfiguration().createStreamClient();

                    enabled = true;
                    return true;
                } catch (InitializationException e) {
                    handleStartFailure(e);
                } catch (RejectedExecutionException e) {
                    // A transport that its executor didn't accept is never started, the router must not claim
                    // to be enabled without it
                    handleStartFailure(new InitializationException("Could not start transports", e));
                } finally {
                    if (!enabled) {
                        // transports started before any failure would otherwise keep running, as disable() only
                        // cleans up an enabled router
                        stopTransports();
                    }
                }
            }
            return false;
        } finally {
            unlock(writeLock);
        }
    }

    @Override
    public boolean disable() throws RouterException {
        lock(writeLock);
        try {
            if (enabled) {
                logger.debug("Disabling network services...");
                stopTransports();
                enabled = false;
                return true;
            }
            return false;
        } finally {
            unlock(writeLock);
        }
    }

    /**
     * Stops and removes all transports and the stream client, must be called while holding the write lock.
     * A transport failing to stop does not prevent the others from being stopped.
     */
    protected void stopTransports() {
        if (streamClient != null) {
            logger.debug("Stopping stream client connection management/pool");
            stopTransport(streamClient::stop, "stream client");
            streamClient = null;
        }

        for (Map.Entry<InetAddress, StreamServer> entry : streamServers.entrySet()) {
            logger.debug("Stopping stream server on address: {}", entry.getKey());
            stopTransport(entry.getValue()::stop, "stream server on address " + entry.getKey());
        }
        streamServers.clear();

        for (Map.Entry<NetworkInterface, MulticastReceiver> entry : multicastReceivers.entrySet()) {
            logger.debug("Stopping multicast receiver on interface: {}", entry.getKey().getDisplayName());
            stopTransport(entry.getValue()::stop, "multicast receiver on interface " + entry.getKey().getDisplayName());
        }
        multicastReceivers.clear();

        for (Map.Entry<InetAddress, DatagramIO> entry : datagramIOs.entrySet()) {
            logger.debug("Stopping datagram I/O on address: {}", entry.getKey());
            stopTransport(entry.getValue()::stop, "datagram I/O on address " + entry.getKey());
        }
        datagramIOs.clear();

        networkAddressFactory = null;
    }

    private void stopTransport(Runnable stop, String transport) {
        try {
            stop.run();
        } catch (RuntimeException e) {
            logger.warn("Failed to stop {}", transport, e);
        }
    }

    @Override
    public void shutdown() throws RouterException {
        disable();
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public void handleStartFailure(InitializationException e) throws InitializationException {
        if (e instanceof NoNetworkException) {
            logger.info("Unable to initialize network router, no network found.");
        } else {
            logger.error("Unable to initialize network router", e);
        }
    }

    @Override
    public List<NetworkAddress> getActiveStreamServers(InetAddress preferredAddress) throws RouterException {
        lock(readLock);
        try {
            if (enabled && !streamServers.isEmpty()) {
                List<NetworkAddress> streamServerAddresses = new ArrayList<>();

                StreamServer preferredServer;
                if (preferredAddress != null && (preferredServer = streamServers.get(preferredAddress)) != null) {
                    streamServerAddresses.add(new NetworkAddress(preferredAddress, preferredServer.getPort(),
                            networkAddressFactory.getHardwareAddress(preferredAddress)

                    ));
                    return streamServerAddresses;
                }

                for (Map.Entry<InetAddress, StreamServer> entry : streamServers.entrySet()) {
                    byte[] hardwareAddress = networkAddressFactory.getHardwareAddress(entry.getKey());
                    streamServerAddresses
                            .add(new NetworkAddress(entry.getKey(), entry.getValue().getPort(), hardwareAddress));
                }
                return streamServerAddresses;
            } else {
                return List.of();
            }
        } finally {
            unlock(readLock);
        }
    }

    @Override
    public List<NetworkAddress> getSearchResponseStreamServers(InetAddress receivedOn, InetAddress controlPoint)
            throws RouterException {
        InetAddress address;
        lock(readLock);
        try {
            if (!enabled) {
                return List.of();
            }
            address = selectUnicastAddress(receivedOn, controlPoint, true);
            if (address == null) {
                logger.debug("No bound stream server on the receiving network for {}", receivedOn);
                return List.of();
            }
        } finally {
            unlock(readLock);
        }

        // The advertised endpoint can be customized independently of the local UDP send socket.
        List<NetworkAddress> endpoints = getActiveStreamServers(address);
        return endpoints.isEmpty() ? List.of() : List.of(endpoints.get(0));
    }

    private InetAddress selectUnicastAddress(InetAddress preferred, InetAddress destination,
            boolean requireStreamServer) {
        // A socket can't send to a destination in another address family than the one of its bound address
        if (datagramIOs.containsKey(preferred) && preferred.getAddress().length == destination.getAddress().length
                && (!requireStreamServer || streamServers.containsKey(preferred))) {
            return preferred;
        }

        NetworkInterface receivingInterface = getNetworkInterface(preferred);
        InetAddress best = null;
        int bestScore = -1;
        for (InetAddress candidate : datagramIOs.keySet()) {
            if (requireStreamServer && !streamServers.containsKey(candidate)) {
                continue;
            }
            if (candidate.getAddress().length != destination.getAddress().length) {
                continue;
            }
            Short prefix = networkAddressFactory.getAddressNetworkPrefixLength(candidate);
            boolean sameNetwork = prefix != null && isInSubnet(preferred, candidate, prefix);
            if (receivingInterface != null ? !receivingInterface.equals(getNetworkInterface(candidate))
                    : preferred != null && !sameNetwork) {
                continue;
            }
            boolean reachesDestination = prefix != null && isInSubnet(destination, candidate, prefix);
            if (requireStreamServer && preferred == null && !reachesDestination) {
                continue;
            }
            int score = reachesDestination ? prefix + 2 : sameNetwork ? 1 : 0;
            if (score > bestScore) {
                best = candidate;
                bestScore = score;
            }
        }
        return best;
    }

    private static NetworkInterface getNetworkInterface(InetAddress address) {
        if (address != null) {
            try {
                return NetworkInterface.getByInetAddress(address);
            } catch (SocketException e) {
                // Fall back to comparing the configured network prefixes.
            }
        }
        return null;
    }

    private static boolean isInSubnet(InetAddress address, InetAddress candidate, int prefix) {
        if (address == null) {
            return false;
        }
        byte[] first = address.getAddress();
        byte[] second = candidate.getAddress();
        if (first.length != second.length || prefix <= 0 || prefix > first.length * Byte.SIZE) {
            return false;
        }
        int wholeBytes = prefix / Byte.SIZE;
        int remainingBits = prefix % Byte.SIZE;
        for (int i = 0; i < wholeBytes; i++) {
            if (first[i] != second[i]) {
                return false;
            }
        }
        return remainingBits == 0
                || (((first[wholeBytes] ^ second[wholeBytes]) & 0xFF) >>> (Byte.SIZE - remainingBits)) == 0;
    }

    /**
     * Obtains the asynchronous protocol {@code Executor} and runs the protocol created
     * by the {@link org.jupnp.protocol.ProtocolFactory} for the given message.
     * <p>
     * If the factory doesn't create a protocol, the message is dropped immediately without
     * creating another thread or consuming further resources. This means we can filter the
     * datagrams in the protocol factory and e.g. completely disable discovery or only
     * allow notification message from some known services we'd like to work with.
     * </p>
     *
     * @param msg The received datagram message.
     */
    @Override
    public void received(IncomingDatagramMessage msg) {
        if (!enabled) {
            logger.debug("Router disabled, ignoring incoming message: {}", msg);
            return;
        }
        try {
            ReceivingAsync protocol = getProtocolFactory().createReceivingAsync(msg);
            if (protocol == null) {
                logger.trace("No protocol, ignoring received message: {}", msg);
                return;
            }
            logger.debug("Received asynchronous message: {}", msg);
            getConfiguration().getRemoteListenerExecutor().execute(protocol);
        } catch (ProtocolCreationException e) {
            logger.warn("Handling received datagram failed", e);
        }
    }

    /**
     * Obtains the synchronous protocol {@code Executor} and runs the
     * {@link org.jupnp.transport.spi.UpnpStream} directly.
     *
     * @param stream The received {@link org.jupnp.transport.spi.UpnpStream}.
     */
    @Override
    public void received(UpnpStream stream) {
        if (!enabled) {
            logger.debug("Router disabled, ignoring incoming: {}", stream);
            stream.rejected(new RejectedExecutionException("Router is disabled"));
            return;
        }
        logger.debug("Received synchronous stream: {}", stream);
        try {
            getConfiguration().getSyncProtocolExecutorService().execute(stream);
        } catch (RejectedExecutionException e) {
            stream.rejected(e);
        }
    }

    /**
     * Sends the UDP datagram on all bound {@link org.jupnp.transport.spi.DatagramIO}s if it is addressed to a
     * multicast group.
     * <p>
     * A unicast datagram (e.g. a search response) is sent only once, otherwise its destination would receive one
     * copy for each bound address. It is sent with the <code>DatagramIO</code> bound to the
     * {@link OutgoingDatagramMessage#getLocalAddress() local address} of the message. If that address is not
     * bound, look for a bound address on the receiving network. It is not sent if no bound address is in the
     * address family of its destination.
     * </p>
     *
     * @param msg The UDP datagram message to send.
     */
    @Override
    public void send(OutgoingDatagramMessage msg) throws RouterException {
        lock(readLock);
        try {
            if (enabled) {
                if (msg.getDestinationAddress().isMulticastAddress()) {
                    for (DatagramIO datagramIO : datagramIOs.values()) {
                        datagramIO.send(msg);
                    }
                } else if (!datagramIOs.isEmpty()) {
                    InetAddress address = selectUnicastAddress(msg.getLocalAddress(), msg.getDestinationAddress(),
                            false);
                    if (address != null) {
                        datagramIOs.get(address).send(msg);
                    } else {
                        logger.debug("No bound datagram socket on the receiving network for {}", msg.getLocalAddress());
                    }
                }
            } else {
                logger.debug("Router disabled, not sending datagram: {}", msg);
            }
        } finally {
            unlock(readLock);
        }
    }

    /**
     * Sends the TCP stream request with the {@link org.jupnp.transport.spi.StreamClient}.
     * <p>
     * The router lock is only held to look up the <code>StreamClient</code>, not while waiting for the response.
     * How long that takes is up to the peer, and a pending request must not prevent the router from being
     * enabled, disabled or shut down. Disabling the router stops the <code>StreamClient</code>, which ends the
     * requests still in progress.
     * </p>
     *
     * @param msg The TCP (HTTP) stream message to send.
     * @return The return value of the {@link org.jupnp.transport.spi.StreamClient#sendRequest(StreamRequestMessage)}
     *         method or <code>null</code> if no <code>StreamClient</code> is available.
     */
    @Override
    public StreamResponseMessage send(StreamRequestMessage msg) throws RouterException {
        StreamClient client;
        lock(readLock);
        try {
            if (!enabled) {
                logger.debug("Router disabled, not sending stream request: {}", msg);
                return null;
            }
            if (streamClient == null) {
                logger.debug("No StreamClient available, not sending: {}", msg);
                return null;
            }
            client = streamClient;
        } finally {
            unlock(readLock);
        }

        logger.debug("Sending via TCP unicast stream: {}", msg);
        try {
            return client.sendRequest(msg);
        } catch (InterruptedException e) {
            throw new RouterException("Sending stream request was interrupted", e);
        }
    }

    @Override
    public int getStreamRequestTimeoutSeconds() {
        try {
            lock(readLock);
        } catch (RouterException e) {
            if (e.getCause() instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return 0;
        }
        try {
            StreamClientConfiguration clientConfiguration = streamClient == null ? null
                    : streamClient.getConfiguration();
            return clientConfiguration == null ? 0 : clientConfiguration.getTimeoutSeconds();
        } finally {
            unlock(readLock);
        }
    }

    /**
     * Sends the given bytes as a broadcast on all bound {@link org.jupnp.transport.spi.DatagramIO}s,
     * using source port 9.
     * <p>
     * TODO: Support source port parameter
     * </p>
     *
     * @param bytes The byte payload of the UDP datagram.
     */
    @Override
    public void broadcast(byte[] bytes) throws RouterException {
        lock(readLock);
        try {
            if (enabled) {
                for (Map.Entry<InetAddress, DatagramIO> entry : datagramIOs.entrySet()) {
                    InetAddress broadcast = networkAddressFactory.getBroadcastAddress(entry.getKey());
                    if (broadcast != null) {
                        logger.debug("Sending UDP datagram to broadcast address: {}", broadcast.getHostAddress());
                        DatagramPacket packet = new DatagramPacket(bytes, bytes.length, broadcast, 9);
                        entry.getValue().send(packet);
                    }
                }
            } else {
                logger.debug("Router disabled, not broadcasting bytes: {}", bytes.length);
            }
        } finally {
            unlock(readLock);
        }
    }

    protected void startInterfaceBasedTransports(Iterator<NetworkInterface> interfaces) throws InitializationException {
        while (interfaces.hasNext()) {
            NetworkInterface networkInterface = interfaces.next();

            // We only have the MulticastReceiver as an interface-based transport
            MulticastReceiver multicastReceiver = getConfiguration().createMulticastReceiver(networkAddressFactory);
            if (multicastReceiver == null) {
                logger.info("Configuration did not create a MulticastReceiver for: {}", networkInterface);
            } else {
                logger.debug("Init multicast receiver on interface: {}", networkInterface.getDisplayName());
                multicastReceiver.init(networkInterface, this, networkAddressFactory,
                        getConfiguration().getDatagramProcessor());

                multicastReceivers.put(networkInterface, multicastReceiver);
            }
        }

        for (Map.Entry<NetworkInterface, MulticastReceiver> entry : multicastReceivers.entrySet()) {
            logger.debug("Starting multicast receiver on interface: {}", entry.getKey().getDisplayName());
            getConfiguration().getMulticastReceiverExecutor().execute(entry.getValue());
        }
    }

    protected void startAddressBasedTransports(Iterator<InetAddress> addresses) throws InitializationException {
        while (addresses.hasNext()) {
            InetAddress address = addresses.next();

            // HTTP servers
            StreamServer streamServer = getConfiguration().createStreamServer(networkAddressFactory);
            if (streamServer == null) {
                logger.info("Configuration did not create a StreamServer for: {}", address);
            } else {
                try {
                    logger.debug("Init stream server on address: {}", address);
                    streamServer.init(address, this);
                    streamServers.put(address, streamServer);
                } catch (InitializationException e) {
                    // Try to recover
                    Throwable cause = Exceptions.unwrap(e);
                    if (cause instanceof BindException) {
                        logger.warn("Failed to init StreamServer. Removing unusable address: {}", address, cause);
                        addresses.remove();
                        continue; // Don't try anything else with this address
                    }
                    throw e;
                }
            }

            // Datagram I/O
            DatagramIO datagramIO = getConfiguration().createDatagramIO(networkAddressFactory);
            if (datagramIO == null) {
                logger.info("Configuration did not create a StreamServer for: {}", address);
            } else {
                logger.debug("Init datagram I/O on address: {}", address);
                datagramIO.init(address, networkAddressFactory.getMulticastResponsePort(), this,
                        getConfiguration().getDatagramProcessor());
                datagramIOs.put(address, datagramIO);
            }
        }

        for (Map.Entry<InetAddress, StreamServer> entry : streamServers.entrySet()) {
            logger.debug("Starting stream server on address: {}", entry.getKey());
            getConfiguration().getStreamServerExecutorService().execute(entry.getValue());
        }

        for (Map.Entry<InetAddress, DatagramIO> entry : datagramIOs.entrySet()) {
            logger.debug("Starting datagram I/O on address: {}", entry.getKey());
            getConfiguration().getDatagramIOExecutor().execute(entry.getValue());
        }
    }

    protected void lock(Lock lock, int timeoutMilliseconds) throws RouterException {
        try {
            logger.trace("Trying to obtain lock with timeout milliseconds '{}': {}", timeoutMilliseconds,
                    lock.getClass().getSimpleName());
            if (lock.tryLock(timeoutMilliseconds, TimeUnit.MILLISECONDS)) {
                logger.trace("Acquired router lock: {}", lock.getClass().getSimpleName());
            } else {
                throw new RouterException("Router wasn't available exclusively after waiting " + timeoutMilliseconds
                        + "ms, lock failed: " + lock.getClass().getSimpleName());
            }
        } catch (InterruptedException e) {
            throw new RouterException(
                    "Interruption while waiting for exclusive access: " + lock.getClass().getSimpleName(), e);
        }
    }

    protected void lock(Lock lock) throws RouterException {
        lock(lock, getLockTimeoutMillis());
    }

    protected void unlock(Lock lock) {
        logger.trace("Releasing router lock: {}", lock.getClass().getSimpleName());
        lock.unlock();
    }

    /**
     * @return Defaults to 6 seconds, should be longer than it takes the router to be enabled/disabled.
     */
    protected int getLockTimeoutMillis() {
        return 6000;
    }
}
