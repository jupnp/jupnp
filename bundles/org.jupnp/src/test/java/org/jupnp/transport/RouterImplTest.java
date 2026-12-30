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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.BindException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.jupnp.DefaultUpnpServiceConfiguration;
import org.jupnp.UpnpServiceImpl;
import org.jupnp.data.SampleData;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.Constants;
import org.jupnp.model.Location;
import org.jupnp.model.NetworkAddress;
import org.jupnp.model.message.IncomingDatagramMessage;
import org.jupnp.model.message.OutgoingDatagramMessage;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.discovery.IncomingSearchRequest;
import org.jupnp.model.message.discovery.OutgoingSearchRequest;
import org.jupnp.model.message.discovery.OutgoingSearchResponseRootDevice;
import org.jupnp.model.message.header.LocationHeader;
import org.jupnp.model.message.header.RootDeviceHeader;
import org.jupnp.model.message.header.STAllHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.protocol.async.ReceivingSearch;
import org.jupnp.registry.Registry;
import org.jupnp.transport.impl.DatagramIOConfigurationImpl;
import org.jupnp.transport.impl.DatagramIOImpl;
import org.jupnp.transport.impl.DatagramProcessorImpl;
import org.jupnp.transport.impl.MulticastReceiverConfigurationImpl;
import org.jupnp.transport.impl.MulticastReceiverImpl;
import org.jupnp.transport.impl.NetworkAddressFactoryImpl;
import org.jupnp.transport.spi.DatagramIO;
import org.jupnp.transport.spi.DatagramProcessor;
import org.jupnp.transport.spi.InitializationException;
import org.jupnp.transport.spi.MulticastReceiver;
import org.jupnp.transport.spi.NetworkAddressFactory;
import org.jupnp.transport.spi.StreamClient;
import org.jupnp.transport.spi.StreamClientConfiguration;
import org.jupnp.transport.spi.StreamServer;
import org.jupnp.transport.spi.UpnpStream;

/**
 * Tests for {@link RouterImpl}.
 *
 * @author Holger Friedrich - Initial contribution
 */
class RouterImplTest {

    @Test
    void reportsRejectedHttpStreamsImmediately() {
        DefaultUpnpServiceConfiguration configuration = new DefaultUpnpServiceConfiguration();
        RouterImpl router = new RouterImpl(configuration, null) {
            {
                enabled = true;
            }
        };
        // A stopped default executor discards ordinary tasks. HTTP streams need a terminal callback.
        configuration.shutdown();
        AtomicReference<Throwable> rejection = new AtomicReference<>();
        router.received(new UpnpStream(null) {
            @Override
            public void rejected(Throwable failure) {
                rejection.set(failure);
            }

            @Override
            public void run() {
                throw new AssertionError("Rejected stream ran");
            }
        });

        assertInstanceOf(RejectedExecutionException.class, rejection.get());
    }

    /**
     * When enabling fails after the multicast receivers were already started (e.g. the only stream server can't
     * be initialized and its address is removed), the receivers must be stopped. Otherwise they keep receiving
     * datagrams for a router that never got enabled, and disable() - which only cleans up an enabled router -
     * would never stop them.
     */
    @Test
    void enableFailureStopsAlreadyStartedMulticastReceivers() throws Exception {
        AtomicInteger receiverStops = new AtomicInteger();
        TestConfiguration configuration = new TestConfiguration(loopbackInterface(), receiverStops) {
            @Override
            public StreamServer createStreamServer(NetworkAddressFactory networkAddressFactory) {
                return proxy(StreamServer.class, (proxy, method, args) -> {
                    if ("init".equals(method.getName())) {
                        throw new InitializationException("stream server not available", new BindException("in use"));
                    }
                    return null;
                });
            }
        };
        try {
            RouterImpl router = new RouterImpl(configuration, null);

            assertFalse(router.enable());
            assertFalse(router.isEnabled());
            assertEquals(1, receiverStops.get(), "multicast receiver started before the failure must be stopped");

            // a later disable() of the never enabled router must neither fail nor stop anything twice
            assertFalse(router.disable());
            assertEquals(1, receiverStops.get());
        } finally {
            configuration.shutdown();
        }
    }

    /**
     * Any failure after the transports were started must stop them, and a transport failing to stop must neither
     * prevent the others from being stopped nor hide the original failure.
     */
    @Test
    void failingStopDoesNotPreventCleanupAfterUnexpectedEnableFailure() throws Exception {
        AtomicInteger receiverStops = new AtomicInteger();
        RuntimeException failure = new IllegalStateException("stream client not available");
        TestConfiguration configuration = new TestConfiguration(loopbackInterface(), receiverStops) {
            @Override
            public StreamServer createStreamServer(NetworkAddressFactory networkAddressFactory) {
                return proxy(StreamServer.class, (proxy, method, args) -> {
                    if ("stop".equals(method.getName())) {
                        throw new IllegalStateException("stream server can't be stopped");
                    }
                    return null;
                });
            }

            @Override
            public StreamClient createStreamClient() {
                throw failure;
            }
        };
        try {
            RouterImpl router = new RouterImpl(configuration, null);

            assertSame(failure, assertThrows(IllegalStateException.class, router::enable));
            assertFalse(router.isEnabled());
            assertEquals(1, receiverStops.get(),
                    "multicast receiver must be stopped despite the failing stream server");
        } finally {
            configuration.shutdown();
        }
    }

    /**
     * The request timeout is the one of the stream client in use, and not known while there is no stream client.
     */
    @Test
    void streamRequestTimeoutIsTheOneOfTheStreamClient() throws Exception {
        StreamClientConfiguration clientConfiguration = proxy(StreamClientConfiguration.class,
                (proxy, method, args) -> "getTimeoutSeconds".equals(method.getName()) ? 7 : null);
        TestConfiguration configuration = new TestConfiguration(loopbackInterface(), new AtomicInteger()) {
            @Override
            public StreamServer createStreamServer(NetworkAddressFactory networkAddressFactory) {
                return proxy(StreamServer.class,
                        (proxy, method, args) -> "getPort".equals(method.getName()) ? 8080 : null);
            }

            @Override
            public StreamClient createStreamClient() {
                return proxy(StreamClient.class, (proxy, method, args) -> {
                    if ("getConfiguration".equals(method.getName())) {
                        return clientConfiguration;
                    }
                    return null;
                });
            }
        };
        try {
            RouterImpl router = new RouterImpl(configuration, null);
            assertEquals(0, router.getStreamRequestTimeoutSeconds());

            assertTrue(router.enable());
            assertEquals(7, router.getStreamRequestTimeoutSeconds());

            assertTrue(router.disable());
            assertEquals(0, router.getStreamRequestTimeoutSeconds());
        } finally {
            configuration.shutdown();
        }
    }

    /**
     * A socket bound to an IPv4 address can't send to an IPv6 destination. A search received from such a source, e.g.
     * with a dual-stack wildcard socket, is not answered instead of failing to send each of its responses.
     */
    @Test
    void searchFromSourceInOtherAddressFamilyThanBoundAddressIsNotAnswered() throws Exception {
        InetAddress boundAddress = InetAddress.getByName("10.99.0.1");
        InetAddress ipv4Requester = InetAddress.getByName("10.99.0.2");
        InetAddress ipv6Requester = InetAddress.getByName("fe80::1");
        List<InetAddress> sentTo = new ArrayList<>();
        TestConfiguration configuration = new TestConfiguration(loopbackInterface(), new AtomicInteger()) {
            @Override
            protected List<InetAddress> getBindAddresses() {
                return List.of(boundAddress);
            }

            @Override
            public StreamServer createStreamServer(NetworkAddressFactory networkAddressFactory) {
                return proxy(StreamServer.class,
                        (proxy, method, args) -> "getPort".equals(method.getName()) ? 8080 : null);
            }

            @Override
            public StreamClient createStreamClient() {
                return proxy(StreamClient.class, (proxy, method, args) -> null);
            }

            @Override
            public DatagramIO createDatagramIO(NetworkAddressFactory networkAddressFactory) {
                return proxy(DatagramIO.class, (proxy, method, args) -> {
                    if ("send".equals(method.getName())) {
                        sentTo.add(((OutgoingDatagramMessage) args[0]).getDestinationAddress());
                    }
                    return null;
                });
            }
        };
        try {
            RouterImpl router = new RouterImpl(configuration, null);
            assertTrue(router.enable());
            LocalDevice localDevice = SampleData.createLocalDevice();

            assertEquals(1, router.getSearchResponseStreamServers(boundAddress, ipv4Requester).size());
            router.send(createSearchResponse(boundAddress, ipv4Requester, localDevice));
            assertEquals(List.of(ipv4Requester), sentTo);

            sentTo.clear();
            assertTrue(router.getSearchResponseStreamServers(boundAddress, ipv6Requester).isEmpty());
            router.send(createSearchResponse(boundAddress, ipv6Requester, localDevice));
            assertTrue(sentTo.isEmpty());

            assertTrue(router.disable());
        } finally {
            configuration.shutdown();
        }
    }

    /**
     * How long a stream request takes is decided by the peer, it can stay unanswered until the stream client
     * gives up. The router must not hold its lock that long: a pending request, e.g. the retrieval of a descriptor
     * that never arrives, would make disable(), enable() and shutdown() fail to obtain the router exclusively.
     */
    @Test
    void pendingStreamRequestDoesNotPreventDisable() throws Exception {
        CountDownLatch requestPending = new CountDownLatch(1);
        CountDownLatch peerAnswers = new CountDownLatch(1);
        TestConfiguration configuration = new TestConfiguration(loopbackInterface(), new AtomicInteger()) {
            @Override
            public StreamServer createStreamServer(NetworkAddressFactory networkAddressFactory) {
                return proxy(StreamServer.class,
                        (proxy, method, args) -> "getPort".equals(method.getName()) ? 8080 : null);
            }

            @Override
            public StreamClient createStreamClient() {
                return proxy(StreamClient.class, (proxy, method, args) -> {
                    if ("sendRequest".equals(method.getName())) {
                        requestPending.countDown();
                        peerAnswers.await();
                    }
                    return null;
                });
            }
        };
        Thread sender = null;
        try {
            RouterImpl router = new RouterImpl(configuration, null) {
                @Override
                protected int getLockTimeoutMillis() {
                    return 500;
                }
            };
            assertTrue(router.enable());

            StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.GET,
                    URI.create("http://127.0.0.1:8080/desc"));
            sender = new Thread(() -> {
                try {
                    router.send(request);
                } catch (RouterException e) {
                    // the request itself is not of interest here
                }
            }, "stream request sender");
            sender.setDaemon(true);
            sender.start();
            assertTrue(requestPending.await(5, TimeUnit.SECONDS), "stream request must have been sent");

            assertTrue(router.disable(), "a pending stream request must not prevent disabling the router");
            assertFalse(router.isEnabled());
        } finally {
            peerAnswers.countDown();
            if (sender != null) {
                sender.join(5000);
            }
            configuration.shutdown();
        }
    }

    /**
     * Multicast datagrams have to be sent on all bound addresses to reach every network. A unicast datagram, such
     * as a search response, must be sent only once and from the address the search was received on. Otherwise its
     * destination, which is the unverified source address of the search, receives one copy for each bound address.
     */
    @Test
    void unicastDatagramIsSentOnceAndMulticastDatagramOnAllBoundAddresses() throws Exception {
        List<InetAddress> bindAddresses = List.of(InetAddress.getByName("10.99.0.1"),
                InetAddress.getByName("10.99.1.1"), InetAddress.getByName("10.99.2.1"));
        List<InetAddress> sentFrom = new ArrayList<>();
        TestConfiguration configuration = new TestConfiguration(loopbackInterface(), new AtomicInteger()) {
            @Override
            protected List<InetAddress> getBindAddresses() {
                return bindAddresses;
            }

            @Override
            public StreamServer createStreamServer(NetworkAddressFactory networkAddressFactory) {
                return proxy(StreamServer.class,
                        (proxy, method, args) -> "getPort".equals(method.getName()) ? 8080 : null);
            }

            @Override
            public StreamClient createStreamClient() {
                return proxy(StreamClient.class, (proxy, method, args) -> null);
            }

            @Override
            public DatagramIO createDatagramIO(NetworkAddressFactory networkAddressFactory) {
                AtomicReference<InetAddress> bindAddress = new AtomicReference<>();
                return proxy(DatagramIO.class, (proxy, method, args) -> {
                    if ("init".equals(method.getName())) {
                        bindAddress.set((InetAddress) args[0]);
                    } else if ("send".equals(method.getName())) {
                        sentFrom.add(bindAddress.get());
                    }
                    return null;
                });
            }
        };
        try {
            RouterImpl router = new RouterImpl(configuration, null) {
                @Override
                public List<NetworkAddress> getActiveStreamServers(InetAddress preferredAddress)
                        throws RouterException {
                    assertEquals(bindAddresses.get(2), preferredAddress);
                    return List.of(new NetworkAddress(bindAddresses.get(0), 9080));
                }
            };
            assertTrue(router.enable());

            router.send(new OutgoingSearchRequest(new STAllHeader(), 1));
            assertEquals(3, sentFrom.size());
            assertEquals(Set.copyOf(bindAddresses), Set.copyOf(sentFrom));

            LocalDevice localDevice = SampleData.createLocalDevice();
            for (InetAddress receivedOnAddress : bindAddresses) {
                sentFrom.clear();
                router.send(createSearchResponse(receivedOnAddress, localDevice));
                assertEquals(List.of(receivedOnAddress), sentFrom);
            }

            // The first address on the receiving network can be excluded from binding.
            sentFrom.clear();
            InetAddress receivedOn = InetAddress.getByName("10.99.2.10");
            InetAddress requester = InetAddress.getByName("10.99.2.20");
            List<NetworkAddress> servers = router.getSearchResponseStreamServers(receivedOn, requester);
            assertEquals(1, servers.size());
            assertEquals(bindAddresses.get(0), servers.get(0).getAddress());
            OutgoingSearchResponseRootDevice reply = new OutgoingSearchResponseRootDevice(
                    new IncomingDatagramMessage<>(new UpnpRequest(UpnpRequest.Method.MSEARCH), requester, 1900,
                            receivedOn),
                    new Location(servers.get(0), "/desc"), localDevice);

            router.send(reply);
            assertEquals(List.of(bindAddresses.get(2)), sentFrom);
            LocationHeader location = reply.getHeaders().getFirstHeader(UpnpHeader.Type.LOCATION, LocationHeader.class);
            assertEquals(bindAddresses.get(0).getHostAddress(), location.getValue().getHost());
            assertEquals(9080, location.getValue().getPort());
            assertTrue(router.getSearchResponseStreamServers(InetAddress.getByName("10.99.3.1"), requester).isEmpty());

            assertTrue(router.disable());
        } finally {
            configuration.shutdown();
        }
    }

    @Test
    void multicastReceptionKeepsItsInterfaceWhenOnlyAnotherInterfaceMatchesTheSubnet() throws Exception {
        InetAddress otherAddress = InetAddress.getByName("127.0.0.1");
        NetworkInterface otherInterface = NetworkInterface.getByInetAddress(otherAddress);
        assumeTrue(otherInterface != null, "IPv4 loopback interface required for this test");

        NetworkInterface receivingInterface = Collections.list(NetworkInterface.getNetworkInterfaces()).stream()
                .filter(iface -> !iface.equals(otherInterface)).findFirst().orElse(null);
        assumeTrue(receivingInterface != null, "a second network interface is required for this test");

        // Use the real loopback subnet as the other interface's subnet. Give the receiving interface a
        // controlled address so the test does not depend on its actual IPv4 configuration.
        Inet4Address receivedOn = (Inet4Address) InetAddress.getByName("192.0.2.10");
        NetworkAddressFactoryImpl factory = new NetworkAddressFactoryImpl() {
            @Override
            protected void discoverNetworkInterfaces() {
                networkInterfaces.add(otherInterface);
                networkInterfaces.add(receivingInterface);
            }

            @Override
            protected void discoverBindAddresses() {
                bindAddresses.add(otherAddress);
                bindAddresses.add(receivedOn);
            }

            @Override
            protected List<InterfaceAddress> getInterfaceAddresses(NetworkInterface iface) {
                return iface.equals(receivingInterface) ? List.of() : super.getInterfaceAddresses(iface);
            }

            @Override
            protected List<InetAddress> getInetAddresses(NetworkInterface iface) {
                return iface.equals(receivingInterface) ? List.of(receivedOn) : super.getInetAddresses(iface);
            }
        };
        InetAddress requester = InetAddress.getByName("127.0.0.2");
        assertEquals(otherAddress, factory.getLocalAddress(otherInterface, false, requester));
        assertEquals(receivedOn, factory.getLocalAddress(receivingInterface, false, requester));
        assertEquals(otherAddress, factory.getUnicastSearchAddress("device.example", requester));
    }

    @Test
    void receiverAnswersUnicastSearchFromItsTargetAddress() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        NetworkInterface loopbackInterface = NetworkInterface.getByInetAddress(loopback);
        assumeTrue(loopbackInterface != null, "IPv4 loopback interface is required");
        InetAddress multicastLocal = null;
        for (NetworkInterface iface : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!iface.isLoopback() && iface.isUp() && iface.supportsMulticast()) {
                multicastLocal = Collections.list(iface.getInetAddresses()).stream()
                        .filter(Inet4Address.class::isInstance).findFirst().orElse(null);
                if (multicastLocal != null) {
                    break;
                }
            }
        }
        assumeTrue(multicastLocal != null, "a second multicast-capable interface with IPv4 is required");
        InetAddress multicastAddress = multicastLocal;
        NetworkInterface multicastInterface = NetworkInterface.getByInetAddress(multicastAddress);

        NetworkAddressFactoryImpl addresses = new NetworkAddressFactoryImpl() {
            @Override
            protected void discoverNetworkInterfaces() {
                networkInterfaces.add(multicastInterface);
                networkInterfaces.add(loopbackInterface);
            }

            @Override
            protected void discoverBindAddresses() {
                bindAddresses.add(loopback);
                bindAddresses.add(multicastAddress);
            }
        };
        TestConfiguration configuration = new TestConfiguration(multicastInterface, new AtomicInteger()) {
            @Override
            public NetworkAddressFactory createNetworkAddressFactory() {
                return addresses;
            }

            @Override
            public StreamServer createStreamServer(NetworkAddressFactory factory) {
                return proxy(StreamServer.class,
                        (proxy, method, args) -> "getPort".equals(method.getName()) ? 8080 : null);
            }

            @Override
            public StreamClient createStreamClient() {
                return null;
            }

            @Override
            public DatagramIO createDatagramIO(NetworkAddressFactory factory) {
                return new DatagramIOImpl(new DatagramIOConfigurationImpl());
            }
        };
        BlockingQueue<IncomingDatagramMessage<UpnpRequest>> requests = new LinkedBlockingQueue<>();
        RouterImpl testRouter = new RouterImpl(configuration, null) {
            @Override
            public void received(IncomingDatagramMessage message) {
                requests.add(message);
            }
        };

        MockUpnpService mock = new MockUpnpService();
        mock.startup();
        mock.getRegistry().addDevice(SampleData.createLocalDevice());
        UpnpServiceImpl discovery = new UpnpServiceImpl(configuration) {
            @Override
            public Router getRouter() {
                return testRouter;
            }

            @Override
            public Registry getRegistry() {
                return mock.getRegistry();
            }
        };
        InetAddress group = InetAddress.getByName(Constants.IPV4_UPNP_MULTICAST_GROUP);
        AtomicInteger receivePort = new AtomicInteger();
        MulticastReceiverImpl receiver = new MulticastReceiverImpl(new MulticastReceiverConfigurationImpl(group, 0)) {
            @Override
            public synchronized void init(NetworkInterface iface, Router r, NetworkAddressFactory factory,
                    DatagramProcessor processor) throws InitializationException {
                super.init(iface, r, factory, processor);
                receivePort.set(socket.getLocalPort());
            }
        };
        try {
            assertTrue(testRouter.enable());
            try {
                receiver.init(loopbackInterface, testRouter, addresses, configuration.getDatagramProcessor());
            } catch (InitializationException e) {
                assumeTrue(false,
                        "joining the multicast group on the loopback interface is required: " + e.getMessage());
            }
            Thread worker = new Thread(receiver, "SSDP test receiver");
            worker.setDaemon(true);
            worker.start();

            assertUnicastSearch(discovery, requests, loopback, receivePort.get());
        } finally {
            receiver.stop();
            testRouter.disable();
            mock.shutdown();
            configuration.shutdown();
        }
    }

    private static void assertUnicastSearch(UpnpServiceImpl discovery,
            BlockingQueue<IncomingDatagramMessage<UpnpRequest>> requests, InetAddress target, int port)
            throws Exception {
        try (MulticastSocket client = new MulticastSocket(new InetSocketAddress(target, 0))) {
            String search = "M-SEARCH * HTTP/1.1\r\nHOST: " + target.getHostAddress() + ":" + port
                    + "\r\nMAN: \"ssdp:discover\"\r\nST: upnp:rootdevice\r\n\r\n";
            byte[] requestBytes = search.getBytes(StandardCharsets.US_ASCII);
            client.send(new DatagramPacket(requestBytes, requestBytes.length, target, port));
            IncomingDatagramMessage<UpnpRequest> request = requests.poll(3, TimeUnit.SECONDS);
            assertNotNull(request, "The SSDP receiver should receive the search");
            assertEquals(target, request.getLocalAddress());
            IncomingSearchRequest searchRequest = new IncomingSearchRequest(request);
            assertTrue(searchRequest.isMANSSDPDiscover(), () -> searchRequest.getHeaders().toString());
            assertInstanceOf(RootDeviceHeader.class, searchRequest.getSearchTarget());
            assertEquals(1, discovery.getRegistry().getLocalDevices().size());
            new ReceivingSearch(discovery, request).run();

            client.setSoTimeout(2000);
            byte[] responseBytes = new byte[1024];
            DatagramPacket response = new DatagramPacket(responseBytes, responseBytes.length);
            client.receive(response);
            assertEquals(target, response.getAddress());
            LocationHeader location = new DatagramProcessorImpl().read(target, response).getHeaders()
                    .getFirstHeader(UpnpHeader.Type.LOCATION, LocationHeader.class);
            assertEquals(target.getHostAddress(), location.getValue().getHost());
            assertEquals(8080, location.getValue().getPort());
            client.setSoTimeout(200);
            assertThrows(SocketTimeoutException.class, () -> client.receive(response));
        }
    }

    private static OutgoingSearchResponseRootDevice createSearchResponse(InetAddress receivedOnAddress,
            LocalDevice localDevice) throws Exception {
        return createSearchResponse(receivedOnAddress, InetAddress.getByName("10.99.0.2"), localDevice);
    }

    private static OutgoingSearchResponseRootDevice createSearchResponse(InetAddress receivedOnAddress,
            InetAddress requester, LocalDevice localDevice) {
        IncomingDatagramMessage<UpnpRequest> searchRequest = new IncomingDatagramMessage<>(
                new UpnpRequest(UpnpRequest.Method.MSEARCH), requester, 1900, receivedOnAddress);
        return new OutgoingSearchResponseRootDevice(searchRequest,
                new Location(new NetworkAddress(receivedOnAddress, 8080), "/desc"), localDevice);
    }

    /**
     * The default executor also runs a task for each message received from a peer and discards tasks while it is
     * saturated. The transports must be started nevertheless when the router is enabled in that situation, nobody
     * would start them later.
     */
    @Test
    void transportsAreStartedWhileDefaultExecutorIsSaturated() throws Exception {
        CountDownLatch transportsRunning = new CountDownLatch(3);
        CountDownLatch releaseDefaultExecutor = new CountDownLatch(1);
        InvocationHandler transport = (proxy, method, args) -> {
            if ("run".equals(method.getName())) {
                transportsRunning.countDown();
            }
            return null;
        };
        TestConfiguration configuration = new TestConfiguration(loopbackInterface(), new AtomicInteger()) {
            @Override
            protected ExecutorService createDefaultExecutorService() {
                // Like the default, but saturated by a single task
                return new ThreadPoolExecutor(1, 1, 10L, TimeUnit.SECONDS, new SynchronousQueue<>(),
                        new ThreadPoolExecutor.DiscardPolicy());
            }

            @Override
            public MulticastReceiver createMulticastReceiver(NetworkAddressFactory networkAddressFactory) {
                return proxy(MulticastReceiver.class, transport);
            }

            @Override
            public StreamServer createStreamServer(NetworkAddressFactory networkAddressFactory) {
                return proxy(StreamServer.class, transport);
            }

            @Override
            public DatagramIO createDatagramIO(NetworkAddressFactory networkAddressFactory) {
                return proxy(DatagramIO.class, transport);
            }

            @Override
            public StreamClient createStreamClient() {
                return proxy(StreamClient.class, (proxy, method, args) -> null);
            }
        };
        try {
            configuration.getAsyncProtocolExecutor().execute(() -> {
                try {
                    releaseDefaultExecutor.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });

            RouterImpl router = new RouterImpl(configuration, null);
            assertTrue(router.enable());
            assertTrue(transportsRunning.await(5, TimeUnit.SECONDS),
                    "multicast receiver, stream server and datagram I/O must have been started");

            assertTrue(router.disable());
        } finally {
            releaseDefaultExecutor.countDown();
            configuration.shutdown();
        }
    }

    /**
     * A router can't be enabled if an executor doesn't accept its transports, e.g. after the configuration has been
     * shut down. It must say so and stop the transports it has initialized.
     */
    @Test
    void enableFailsAndStopsTransportsIfExecutorRejectsThem() throws Exception {
        AtomicInteger receiverStops = new AtomicInteger();
        TestConfiguration configuration = new TestConfiguration(loopbackInterface(), receiverStops) {
            @Override
            public StreamServer createStreamServer(NetworkAddressFactory networkAddressFactory) {
                return proxy(StreamServer.class, (proxy, method, args) -> null);
            }

            @Override
            public StreamClient createStreamClient() {
                return proxy(StreamClient.class, (proxy, method, args) -> null);
            }
        };
        configuration.shutdown();

        RouterImpl router = new RouterImpl(configuration, null);

        assertFalse(router.enable());
        assertFalse(router.isEnabled());
        assertEquals(1, receiverStops.get());
    }

    private static NetworkInterface loopbackInterface() throws SocketException {
        NetworkInterface networkInterface = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress());
        assumeTrue(networkInterface != null, "loopback interface required for this test");
        return networkInterface;
    }

    /**
     * One network interface and the loopback bind address (unless overridden), a multicast receiver counting its
     * stops and no datagram I/O.
     */
    private static class TestConfiguration extends DefaultUpnpServiceConfiguration {
        private final NetworkInterface networkInterface;
        private final AtomicInteger receiverStops;

        TestConfiguration(NetworkInterface networkInterface, AtomicInteger receiverStops) {
            this.networkInterface = networkInterface;
            this.receiverStops = receiverStops;
        }

        protected List<InetAddress> getBindAddresses() {
            return List.of(InetAddress.getLoopbackAddress());
        }

        @Override
        public NetworkAddressFactory createNetworkAddressFactory() {
            List<NetworkInterface> interfaces = new ArrayList<>(List.of(networkInterface));
            List<InetAddress> bindAddresses = new ArrayList<>(getBindAddresses());
            return proxy(NetworkAddressFactory.class, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "getNetworkInterfaces":
                        return interfaces.iterator();
                    case "getBindAddresses":
                        return bindAddresses.iterator();
                    case "getAddressNetworkPrefixLength":
                        return (short) 24;
                    case "hasUsableNetwork":
                        return !bindAddresses.isEmpty();
                    case "getMulticastResponsePort":
                    case "getMulticastPort":
                    case "getStreamListenPort":
                        return 0;
                    default:
                        return null;
                }
            });
        }

        @Override
        public MulticastReceiver createMulticastReceiver(NetworkAddressFactory networkAddressFactory) {
            return proxy(MulticastReceiver.class, (proxy, method, args) -> {
                if ("stop".equals(method.getName())) {
                    receiverStops.incrementAndGet();
                }
                return null;
            });
        }

        @Override
        public DatagramIO createDatagramIO(NetworkAddressFactory networkAddressFactory) {
            return null;
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(RouterImplTest.class.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        if ("hashCode".equals(method.getName())) {
                            return System.identityHashCode(proxy);
                        } else if ("equals".equals(method.getName())) {
                            return proxy == args[0];
                        }
                        return type.getSimpleName() + "Proxy";
                    }
                    return handler.invoke(proxy, method, args);
                }));
    }
}
