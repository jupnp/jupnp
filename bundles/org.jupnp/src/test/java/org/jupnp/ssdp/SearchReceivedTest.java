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
package org.jupnp.ssdp;

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.jupnp.UpnpService;
import org.jupnp.data.SampleData;
import org.jupnp.data.SampleUSNHeaders;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.Constants;
import org.jupnp.model.DiscoveryOptions;
import org.jupnp.model.Namespace;
import org.jupnp.model.message.IncomingDatagramMessage;
import org.jupnp.model.message.OutgoingDatagramMessage;
import org.jupnp.model.message.UpnpMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.discovery.IncomingSearchRequest;
import org.jupnp.model.message.header.DeviceTypeHeader;
import org.jupnp.model.message.header.DeviceUSNHeader;
import org.jupnp.model.message.header.EXTHeader;
import org.jupnp.model.message.header.HostHeader;
import org.jupnp.model.message.header.MANHeader;
import org.jupnp.model.message.header.MXHeader;
import org.jupnp.model.message.header.MaxAgeHeader;
import org.jupnp.model.message.header.RootDeviceHeader;
import org.jupnp.model.message.header.STAllHeader;
import org.jupnp.model.message.header.ServiceTypeHeader;
import org.jupnp.model.message.header.ServiceUSNHeader;
import org.jupnp.model.message.header.UDNHeader;
import org.jupnp.model.message.header.USNRootDeviceHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.meta.Service;
import org.jupnp.model.types.DeviceType;
import org.jupnp.model.types.NotificationSubtype;
import org.jupnp.model.types.ServiceType;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDAServiceType;
import org.jupnp.model.types.UDN;
import org.jupnp.protocol.async.ReceivingSearch;
import org.jupnp.util.URIUtil;

class SearchReceivedTest {

    @Test
    void receivedSearchAll() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice localDevice = SampleData.createLocalDevice();
        LocalDevice embeddedDevice = localDevice.getEmbeddedDevices()[0];
        upnpService.getRegistry().addDevice(localDevice);

        IncomingSearchRequest searchMsg = createRequestMessage();
        searchMsg.getHeaders().add(UpnpHeader.Type.MAN, new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
        searchMsg.getHeaders().add(UpnpHeader.Type.MX, new MXHeader(1));
        searchMsg.getHeaders().add(UpnpHeader.Type.ST, new STAllHeader());
        searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());

        ReceivingSearch prot = createProtocol(upnpService, searchMsg);
        prot.run();

        assertEquals(10, upnpService.getRouter().getOutgoingDatagramMessages().size());

        for (OutgoingDatagramMessage msg : upnpService.getRouter().getOutgoingDatagramMessages()) {
            // SampleData.debugMsg(msg);
            assertSearchResponseBasics(upnpService.getConfiguration().getNamespace(), msg, localDevice);
        }

        SampleUSNHeaders.assertUSNHeaders(upnpService.getRouter().getOutgoingDatagramMessages(), localDevice,
                embeddedDevice, UpnpHeader.Type.ST);
    }

    @Test
    void receivedSearchRoot() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice localDevice = SampleData.createLocalDevice();
        upnpService.getRegistry().addDevice(localDevice);

        IncomingSearchRequest searchMsg = createRequestMessage();
        searchMsg.getHeaders().add(UpnpHeader.Type.MAN, new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
        searchMsg.getHeaders().add(UpnpHeader.Type.MX, new MXHeader(1));
        searchMsg.getHeaders().add(UpnpHeader.Type.ST, new RootDeviceHeader());
        searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());

        ReceivingSearch prot = createProtocol(upnpService, searchMsg);
        prot.run();

        assertEquals(1, upnpService.getRouter().getOutgoingDatagramMessages().size());

        assertSearchResponseBasics(upnpService.getConfiguration().getNamespace(),
                upnpService.getRouter().getOutgoingDatagramMessages().get(0), localDevice);
        assertEquals(new RootDeviceHeader().getString(), upnpService.getRouter().getOutgoingDatagramMessages().get(0)
                .getHeaders().getFirstHeader(UpnpHeader.Type.ST).getString());
        assertEquals(localDevice.getIdentity().getUdn().toString() + USNRootDeviceHeader.ROOT_DEVICE_SUFFIX,
                upnpService.getRouter().getOutgoingDatagramMessages().get(0).getHeaders()
                        .getFirstHeader(UpnpHeader.Type.USN).getString());
    }

    @Test
    void receivedSearchUDN() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice localDevice = SampleData.createLocalDevice();
        upnpService.getRegistry().addDevice(localDevice);

        IncomingSearchRequest searchMsg = createRequestMessage();
        searchMsg.getHeaders().add(UpnpHeader.Type.MAN, new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
        searchMsg.getHeaders().add(UpnpHeader.Type.MX, new MXHeader(1));
        searchMsg.getHeaders().add(UpnpHeader.Type.ST, new UDNHeader(localDevice.getIdentity().getUdn()));
        searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());

        ReceivingSearch prot = createProtocol(upnpService, searchMsg);
        prot.run();

        assertEquals(1, upnpService.getRouter().getOutgoingDatagramMessages().size());

        assertSearchResponseBasics(upnpService.getConfiguration().getNamespace(),
                upnpService.getRouter().getOutgoingDatagramMessages().get(0), localDevice);
        assertEquals(new UDNHeader(localDevice.getIdentity().getUdn()).getString(), upnpService.getRouter()
                .getOutgoingDatagramMessages().get(0).getHeaders().getFirstHeader(UpnpHeader.Type.ST).getString());
        assertEquals(new UDNHeader(localDevice.getIdentity().getUdn()).getString(), upnpService.getRouter()
                .getOutgoingDatagramMessages().get(0).getHeaders().getFirstHeader(UpnpHeader.Type.USN).getString());
    }

    @Test
    void receivedSearchDeviceType() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice localDevice = SampleData.createLocalDevice();
        upnpService.getRegistry().addDevice(localDevice);

        IncomingSearchRequest searchMsg = createRequestMessage();
        searchMsg.getHeaders().add(UpnpHeader.Type.MAN, new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
        searchMsg.getHeaders().add(UpnpHeader.Type.MX, new MXHeader(1));
        searchMsg.getHeaders().add(UpnpHeader.Type.ST, new DeviceTypeHeader(localDevice.getType()));
        searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());

        ReceivingSearch prot = createProtocol(upnpService, searchMsg);
        prot.run();

        assertEquals(1, upnpService.getRouter().getOutgoingDatagramMessages().size());

        assertSearchResponseBasics(upnpService.getConfiguration().getNamespace(),
                upnpService.getRouter().getOutgoingDatagramMessages().get(0), localDevice);
        assertEquals(new DeviceTypeHeader(localDevice.getType()).getString(), upnpService.getRouter()
                .getOutgoingDatagramMessages().get(0).getHeaders().getFirstHeader(UpnpHeader.Type.ST).getString());
        assertEquals(new DeviceUSNHeader(localDevice.getIdentity().getUdn(), localDevice.getType()).getString(),
                upnpService.getRouter().getOutgoingDatagramMessages().get(0).getHeaders()
                        .getFirstHeader(UpnpHeader.Type.USN).getString());
    }

    @Test
    void receivedSearchServiceType() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice localDevice = SampleData.createLocalDevice();
        Service service = localDevice.getServices()[0];
        upnpService.getRegistry().addDevice(localDevice);

        IncomingSearchRequest searchMsg = createRequestMessage();
        searchMsg.getHeaders().add(UpnpHeader.Type.MAN, new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
        searchMsg.getHeaders().add(UpnpHeader.Type.MX, new MXHeader(1));
        searchMsg.getHeaders().add(UpnpHeader.Type.ST, new ServiceTypeHeader(service.getServiceType()));
        searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());

        ReceivingSearch prot = createProtocol(upnpService, searchMsg);
        prot.run();

        assertEquals(1, upnpService.getRouter().getOutgoingDatagramMessages().size());

        assertSearchResponseBasics(upnpService.getConfiguration().getNamespace(),
                upnpService.getRouter().getOutgoingDatagramMessages().get(0), localDevice);
        assertEquals(new ServiceTypeHeader(service.getServiceType()).getString(), upnpService.getRouter()
                .getOutgoingDatagramMessages().get(0).getHeaders().getFirstHeader(UpnpHeader.Type.ST).getString());
        assertEquals(new ServiceUSNHeader(localDevice.getIdentity().getUdn(), service.getServiceType()).getString(),
                upnpService.getRouter().getOutgoingDatagramMessages().get(0).getHeaders()
                        .getFirstHeader(UpnpHeader.Type.USN).getString());
    }

    @Test
    void receivedInvalidST() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        IncomingSearchRequest searchMsg = createRequestMessage();
        searchMsg.getHeaders().add(UpnpHeader.Type.MAN, new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
        searchMsg.getHeaders().add(UpnpHeader.Type.MX, new MXHeader(1));
        searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());

        ReceivingSearch prot = createProtocol(upnpService, searchMsg);
        prot.run();

        assertEquals(0, upnpService.getRouter().getOutgoingDatagramMessages().size());
    }

    @Test
    void receivedInvalidMX() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        IncomingSearchRequest searchMsg = createRequestMessage();
        searchMsg.getHeaders().add(UpnpHeader.Type.MAN, new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
        searchMsg.getHeaders().add(UpnpHeader.Type.ST, new STAllHeader());
        searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());

        ReceivingSearch prot = createProtocol(upnpService, searchMsg);
        prot.run();

        assertEquals(0, upnpService.getRouter().getOutgoingDatagramMessages().size());
    }

    @Test
    void receivedNonAdvertised() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice localDevice = SampleData.createLocalDevice();

        // Disable advertising
        upnpService.getRegistry().addDevice(localDevice, new DiscoveryOptions(false));

        IncomingSearchRequest searchMsg = createRequestMessage();
        searchMsg.getHeaders().add(UpnpHeader.Type.MAN, new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
        searchMsg.getHeaders().add(UpnpHeader.Type.MX, new MXHeader(1));
        searchMsg.getHeaders().add(UpnpHeader.Type.ST, new STAllHeader());
        searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());

        ReceivingSearch prot = createProtocol(upnpService, searchMsg);
        prot.run();

        assertEquals(0, upnpService.getRouter().getOutgoingDatagramMessages().size());

        // Enable advertising
        upnpService.getRegistry().setDiscoveryOptions(localDevice.getIdentity().getUdn(), new DiscoveryOptions(true));

        prot = createProtocol(upnpService, searchMsg);
        prot.run();

        assertEquals(10, upnpService.getRouter().getOutgoingDatagramMessages().size());
    }

    @Test
    void receivedSearchIgnoresRemoteDevices() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        // Only local devices are advertised, a search request must not walk the remote device graphs
        AtomicInteger remoteSearches = new AtomicInteger();
        DeviceType deviceType = new UDADeviceType("Foo", 1);
        RemoteDevice remoteDevice = new RemoteDevice(SampleData.createRemoteDeviceIdentity(), deviceType,
                new DeviceDetails("Foo"), new RemoteService[0]) {
            @Override
            public RemoteDevice findDevice(UDN udn) {
                remoteSearches.incrementAndGet();
                return super.findDevice(udn);
            }

            @Override
            public RemoteDevice[] findDevices(DeviceType deviceType) {
                remoteSearches.incrementAndGet();
                return super.findDevices(deviceType);
            }

            @Override
            public RemoteDevice[] findDevices(ServiceType serviceType) {
                remoteSearches.incrementAndGet();
                return super.findDevices(serviceType);
            }
        };
        upnpService.getRegistry().addDevice(remoteDevice);
        assertEquals(1, upnpService.getRegistry().getRemoteDevices().size());
        remoteSearches.set(0);

        UpnpHeader[] searchTargets = { new UDNHeader(new UDN("not-registered")), new DeviceTypeHeader(deviceType),
                new ServiceTypeHeader(new UDAServiceType("Foo", 1)) };

        for (UpnpHeader searchTarget : searchTargets) {
            IncomingSearchRequest searchMsg = createRequestMessage();
            searchMsg.getHeaders().add(UpnpHeader.Type.MAN,
                    new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
            searchMsg.getHeaders().add(UpnpHeader.Type.MX, new MXHeader(1));
            searchMsg.getHeaders().add(UpnpHeader.Type.ST, searchTarget);
            searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());

            ReceivingSearch prot = createProtocol(upnpService, searchMsg);
            prot.run();

            assertEquals(0, upnpService.getRouter().getOutgoingDatagramMessages().size());
            assertEquals(0, remoteSearches.get(), "Remote devices searched for " + searchTarget.getString());
        }
    }

    @Test
    void receivedSearchIsAnsweredAfterRandomDelay() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice localDevice = SampleData.createLocalDevice();
        upnpService.getRegistry().addDevice(localDevice);

        IncomingSearchRequest searchMsg = createRequestMessage();
        searchMsg.getHeaders().add(UpnpHeader.Type.MAN, new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
        searchMsg.getHeaders().add(UpnpHeader.Type.MX, new MXHeader(1));
        searchMsg.getHeaders().add(UpnpHeader.Type.ST, new RootDeviceHeader());
        searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());

        // This is the only test which really waits for the delay, it is told when the reply has been sent
        AtomicInteger delay = new AtomicInteger(-1);
        CountDownLatch replied = new CountDownLatch(1);
        ReceivingSearch prot = new ReceivingSearch(upnpService, searchMsg) {
            @Override
            protected void scheduleReply(Runnable reply, int delayMillis) {
                delay.set(delayMillis);
                super.scheduleReply(() -> {
                    try {
                        reply.run();
                    } finally {
                        replied.countDown();
                    }
                }, delayMillis);
            }
        };
        prot.run();

        assertTrue(delay.get() >= 0 && delay.get() < 1000, "Delay of " + delay.get() + " ms is not within MX");
        assertTrue(replied.await(30, TimeUnit.SECONDS));
        assertEquals(1, upnpService.getRouter().getOutgoingDatagramMessages().size());
    }

    @Test
    void receivedSearchReleasesPendingReplyThatCannotBeScheduled() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice localDevice = SampleData.createLocalDevice();
        upnpService.getRegistry().addDevice(localDevice);

        IncomingSearchRequest searchMsg = createRequestMessage();
        searchMsg.getHeaders().add(UpnpHeader.Type.MAN, new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
        searchMsg.getHeaders().add(UpnpHeader.Type.MX, new MXHeader(1));
        searchMsg.getHeaders().add(UpnpHeader.Type.ST, new RootDeviceHeader());
        searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());

        // Fail more often than replies may be pending at the same time
        for (int i = 0; i < 1000; i++) {
            ReceivingSearch prot = new ReceivingSearch(upnpService, searchMsg) {
                @Override
                protected void scheduleReply(Runnable reply, int delayMillis) {
                    throw new IllegalStateException("Scheduling failed");
                }
            };
            assertThrows(IllegalStateException.class, prot::run);
        }
        assertEquals(0, upnpService.getRouter().getOutgoingDatagramMessages().size());

        ReceivingSearch prot = createProtocol(upnpService, searchMsg);
        prot.run();

        assertEquals(1, upnpService.getRouter().getOutgoingDatagramMessages().size());
    }

    @Test
    void receivedSearchIsAnsweredThroughSchedulerOfConfiguration() throws Exception {
        List<Long> delays = new CopyOnWriteArrayList<>();
        CountDownLatch replied = new CountDownLatch(1);
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1) {
            @Override
            public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
                delays.add(unit.toMillis(delay));
                return super.schedule(command, delay, unit);
            }

            @Override
            protected void afterExecute(Runnable runnable, Throwable throwable) {
                super.afterExecute(runnable, throwable);
                replied.countDown();
            }
        };
        MockUpnpService upnpService = createUpnpService(() -> scheduler);
        try {
            new ReceivingSearch(upnpService, createRootDeviceSearch()).run();

            assertEquals(1, delays.size());
            assertTrue(delays.get(0) >= 0 && delays.get(0) < 1000,
                    "Delay of " + delays.get(0) + " ms is not within MX");
            assertTrue(replied.await(30, TimeUnit.SECONDS));
            assertEquals(1, upnpService.getRouter().getOutgoingDatagramMessages().size());
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    void receivedSearchIsAnsweredWithoutDelayWithoutScheduler() throws Exception {
        MockUpnpService upnpService = createUpnpService(() -> null);

        new ReceivingSearch(upnpService, createRootDeviceSearch()).run();

        // The protocol executor of the mock configuration runs the reply on the calling thread
        assertEquals(1, upnpService.getRouter().getOutgoingDatagramMessages().size());
    }

    @Test
    void receivedSearchIsDroppedWhenSchedulerHasBeenShutDown() throws Exception {
        MockUpnpService upnpService = createUpnpService(new MockUpnpServiceConfiguration());
        ScheduledExecutorService scheduler = upnpService.getConfiguration().getSearchResponseScheduler();
        assertNotNull(scheduler);

        upnpService.getConfiguration().shutdown();
        assertTrue(scheduler.isShutdown());

        ReceivingSearch prot = new ReceivingSearch(upnpService, createRootDeviceSearch());
        assertDoesNotThrow(prot::run);
        assertEquals(0, upnpService.getRouter().getOutgoingDatagramMessages().size());
    }

    @Test
    void receivedSearchIsDroppedWhenTooManyRepliesArePending() throws Exception {
        AtomicReference<ScheduledThreadPoolExecutor> scheduler = new AtomicReference<>(
                new ScheduledThreadPoolExecutor(1));
        MockUpnpService upnpService = createUpnpService(scheduler::get);
        CountDownLatch release = new CountDownLatch(1);
        try {
            // The replies stay in the queue as long as the only thread of the scheduler is busy
            blockThread(scheduler.get(), release);
            for (int i = 0; i < 256; i++) {
                new ReceivingSearch(upnpService, createRootDeviceSearch()).run();
            }
            assertEquals(256, scheduler.get().getQueue().size());

            new ReceivingSearch(upnpService, createRootDeviceSearch()).run();
            assertEquals(256, scheduler.get().getQueue().size());

            // Nothing remains pending when the scheduler is shut down, a configuration which is started again
            // creates a new one
            scheduler.get().shutdownNow();
            assertEquals(0, scheduler.get().getQueue().size());
            scheduler.set(new ScheduledThreadPoolExecutor(1));
            blockThread(scheduler.get(), release);

            new ReceivingSearch(upnpService, createRootDeviceSearch()).run();
            assertEquals(1, scheduler.get().getQueue().size());
            assertEquals(0, upnpService.getRouter().getOutgoingDatagramMessages().size());
        } finally {
            release.countDown();
            scheduler.get().shutdownNow();
        }
    }

    /**
     * Occupies the only thread of the scheduler until the latch is released.
     */
    private static void blockThread(ScheduledThreadPoolExecutor scheduler, CountDownLatch release)
            throws InterruptedException {
        CountDownLatch blocked = new CountDownLatch(1);
        scheduler.execute(() -> {
            blocked.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(blocked.await(30, TimeUnit.SECONDS));
    }

    /**
     * @param scheduler Supplies the search response scheduler of the configuration.
     * @return A started service with a registered local device.
     */
    private static MockUpnpService createUpnpService(Supplier<ScheduledExecutorService> scheduler) throws Exception {
        return createUpnpService(new MockUpnpServiceConfiguration() {
            @Override
            public ScheduledExecutorService getSearchResponseScheduler() {
                return scheduler.get();
            }
        });
    }

    /**
     * @return A started service with a registered local device.
     */
    private static MockUpnpService createUpnpService(MockUpnpServiceConfiguration configuration) throws Exception {
        MockUpnpService upnpService = new MockUpnpService(configuration);
        upnpService.startup();
        upnpService.getRegistry().addDevice(SampleData.createLocalDevice());
        return upnpService;
    }

    private IncomingSearchRequest createRootDeviceSearch() throws UnknownHostException {
        IncomingSearchRequest searchMsg = createRequestMessage();
        searchMsg.getHeaders().add(UpnpHeader.Type.MAN, new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
        searchMsg.getHeaders().add(UpnpHeader.Type.MX, new MXHeader(1));
        searchMsg.getHeaders().add(UpnpHeader.Type.ST, new RootDeviceHeader());
        searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());
        return searchMsg;
    }

    /**
     * The reply to a search is sent after a random delay of up to MX seconds. The tests don't wait for it, the reply
     * is sent before the protocol returns.
     */
    protected ReceivingSearch createProtocol(UpnpService upnpService, IncomingSearchRequest searchMsg) {
        return new ReceivingSearch(upnpService, searchMsg) {
            @Override
            protected void scheduleReply(Runnable reply, int delayMillis) {
                reply.run();
            }
        };
    }

    protected void assertSearchResponseBasics(Namespace namespace, UpnpMessage msg, LocalDevice rootDevice) {
        assertEquals(new MaxAgeHeader(rootDevice.getIdentity().getMaxAgeSeconds()).getString(),
                msg.getHeaders().getFirstHeader(UpnpHeader.Type.MAX_AGE).getString());
        assertEquals(new EXTHeader().getString(), msg.getHeaders().getFirstHeader(UpnpHeader.Type.EXT).getString());
        assertEquals(URIUtil.createAbsoluteURL(SampleData.getLocalBaseURL(), namespace.getDescriptorPath(rootDevice))
                .toString(), msg.getHeaders().getFirstHeader(UpnpHeader.Type.LOCATION).getString());
        assertNotNull(msg.getHeaders().getFirstHeader(UpnpHeader.Type.SERVER).getString());
    }

    protected IncomingSearchRequest createRequestMessage() throws UnknownHostException {
        return new IncomingSearchRequest(new IncomingDatagramMessage<>(new UpnpRequest(UpnpRequest.Method.MSEARCH),
                InetAddress.getByName("127.0.0.1"), Constants.UPNP_MULTICAST_PORT, InetAddress.getByName("127.0.0.1")));
    }

    @Test
    void receivedNonAdvertisedEmbedded() throws Exception {
        checkNonAdvertisedEmbedded(true);
    }

    @Test
    void receivedExplicitlyNonAdvertisedEmbeddedOfAdvertisedRoot() throws Exception {
        checkNonAdvertisedEmbedded(false);
    }

    private void checkNonAdvertisedEmbedded(boolean disableRoot) throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice localDevice = SampleData.createLocalDevice();
        LocalDevice embeddedDevice = localDevice.getEmbeddedDevices()[0];

        upnpService.getRegistry().addDevice(localDevice, new DiscoveryOptions(!disableRoot));
        if (!disableRoot) {
            upnpService.getRegistry().setDiscoveryOptions(embeddedDevice.getIdentity().getUdn(),
                    new DiscoveryOptions(false));
        }

        UpnpHeader[] searchTargets = { new UDNHeader(embeddedDevice.getIdentity().getUdn()),
                new DeviceTypeHeader(embeddedDevice.getType()),
                new ServiceTypeHeader(embeddedDevice.getServices()[0].getServiceType()) };

        for (UpnpHeader searchTarget : searchTargets) {
            IncomingSearchRequest searchMsg = createRequestMessage();
            searchMsg.getHeaders().add(UpnpHeader.Type.MAN,
                    new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
            searchMsg.getHeaders().add(UpnpHeader.Type.MX, new MXHeader(1));
            searchMsg.getHeaders().add(UpnpHeader.Type.ST, searchTarget);
            searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());

            ReceivingSearch prot = createProtocol(upnpService, searchMsg);
            prot.run();

            assertEquals(0, upnpService.getRouter().getOutgoingDatagramMessages().size());
        }

        LocalDevice disabled = disableRoot ? localDevice : embeddedDevice;
        upnpService.getRegistry().setDiscoveryOptions(disabled.getIdentity().getUdn(), new DiscoveryOptions(true));

        IncomingSearchRequest searchMsg = createRequestMessage();
        searchMsg.getHeaders().add(UpnpHeader.Type.MAN, new MANHeader(NotificationSubtype.DISCOVER.getHeaderString()));
        searchMsg.getHeaders().add(UpnpHeader.Type.MX, new MXHeader(1));
        searchMsg.getHeaders().add(UpnpHeader.Type.ST, new UDNHeader(embeddedDevice.getIdentity().getUdn()));
        searchMsg.getHeaders().add(UpnpHeader.Type.HOST, new HostHeader());

        ReceivingSearch prot = createProtocol(upnpService, searchMsg);
        prot.run();

        assertEquals(1, upnpService.getRouter().getOutgoingDatagramMessages().size());
    }
}
