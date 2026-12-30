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
package org.jupnp.gena;

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetAddress;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jupnp.UpnpService;
import org.jupnp.data.SampleData;
import org.jupnp.mock.MockProtocolFactory;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.ServiceManager;
import org.jupnp.model.gena.LocalGENASubscription;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.header.CallbackHeader;
import org.jupnp.model.message.header.EventSequenceHeader;
import org.jupnp.model.message.header.NTEventHeader;
import org.jupnp.model.message.header.SubscriptionIdHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;
import org.jupnp.protocol.ProtocolFactory;
import org.jupnp.protocol.sync.ReceivingSubscribe;
import org.jupnp.protocol.sync.SendingEvent;

/**
 * A subscriber decides how long the delivery of an event takes and which host names have to be looked up, this must not
 * occupy more than a limited amount of memory and threads.
 */
class IncomingSubscriptionLimitsTest {

    private static final int MAX_INITIAL_EVENT_CHANGES = 64;
    private static final int MAX_CALLBACK_NAME_LOOKUPS = 4;

    private final List<Runnable> initialEvents = new ArrayList<>();
    private boolean failOnEvent;

    private MockUpnpService upnpService;
    private LocalDevice device;
    private LocalService<?> service;

    @BeforeEach
    void setUp() throws Exception {
        upnpService = new MockUpnpService(new MockUpnpServiceConfiguration() {
            @Override
            public void executeInitialEvent(Runnable notification) {
                initialEvents.add(notification);
            }
        }) {
            @Override
            protected ProtocolFactory createProtocolFactory(UpnpService service, boolean sendsAlive) {
                return new MockProtocolFactory(service, sendsAlive) {
                    @Override
                    public SendingEvent createSendingEvent(LocalGENASubscription subscription) {
                        if (failOnEvent) {
                            throw new OutOfMemoryError("Simulated");
                        }
                        return super.createSendingEvent(subscription);
                    }
                };
            }
        };
        upnpService.startup();
        device = GenaSampleData.createTestDevice(GenaSampleData.LocalTestService.class);
        upnpService.getRegistry().addDevice(device);
        service = SampleData.getFirstService(device);
    }

    @AfterEach
    void tearDown() {
        upnpService.shutdown();
    }

    @Test
    void changesDuringInitialEventAreSentUpToTheLimit() throws Exception {
        String subscriptionId = subscribeWithPendingInitialEvent();

        fireChanges(MAX_INITIAL_EVENT_CHANGES);
        // Nothing to send, e.g. because all changes were moderated
        service.getManager().getPropertyChangeSupport().firePropertyChange(ServiceManager.EVENTED_STATE_VARIABLES, null,
                List.of());
        assertNotNull(upnpService.getRegistry().getLocalSubscription(subscriptionId));

        initialEvents.get(0).run();
        List<StreamRequestMessage> sent = upnpService.getRouter().getSentStreamRequestMessages();
        assertEquals(1 + MAX_INITIAL_EVENT_CHANGES, sent.size());
        for (int i = 0; i < sent.size(); i++) {
            assertEquals((long) i, sent.get(i).getHeaders()
                    .getFirstHeader(UpnpHeader.Type.SEQ, EventSequenceHeader.class).getValue().getValue());
        }

        // Later changes are not queued anymore
        fireChanges(1);
        assertEquals(2 + MAX_INITIAL_EVENT_CHANGES, sent.size());
    }

    @Test
    void subscriptionEndsWhenTooManyChangesAreQueuedDuringInitialEvent() throws Exception {
        String subscriptionId = subscribeWithPendingInitialEvent();

        fireChanges(MAX_INITIAL_EVENT_CHANGES + 1);
        assertNull(upnpService.getRegistry().getLocalSubscription(subscriptionId));

        // Nothing is sent to a subscription that has ended
        initialEvents.get(0).run();
        fireChanges(1);
        assertEquals(0, upnpService.getRouter().getSentStreamRequestMessages().size());
    }

    @Test
    void subscriptionEndsWhenInitialEventCannotBePrepared() throws Exception {
        ReceivingSubscribe protocol = createProtocol("192.168.1.20");
        protocol.run();
        String subscriptionId = getSubscriptionId(protocol);

        failOnEvent = true;
        assertThrows(OutOfMemoryError.class, () -> protocol.responseSent(protocol.getOutputMessage()));

        assertNull(upnpService.getRegistry().getLocalSubscription(subscriptionId));
    }

    @Test
    void deviceRemovedWhileRequestIsProcessed() throws Exception {
        ReceivingSubscribe protocol = new ReceivingSubscribe(upnpService, createRequest("192.168.1.20")) {
            @Override
            protected InetAddress getCallbackAddress(String host) throws UnknownHostException {
                upnpService.getRegistry().removeDevice(device);
                return super.getCallbackAddress(host);
            }
        };
        protocol.run();

        // Like a request that arrives after the device was removed
        assertNull(protocol.getOutputMessage());
        protocol.responseSent(null);
        assertEquals(List.of(), initialEvents);
    }

    @Test
    void onlyFirstCallbackHostsAreLookedUp() throws Exception {
        List<String> hosts = new ArrayList<>();
        ReceivingSubscribe protocol = createProtocol(hosts, "a.invalid", "b.invalid", "c.invalid", "d.invalid",
                "e.invalid");
        protocol.run();

        assertEquals(UpnpResponse.Status.OK.getStatusCode(),
                protocol.getOutputMessage().getOperation().getStatusCode());
        assertEquals(List.of("a.invalid", "b.invalid", "c.invalid", "d.invalid"), hosts);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void callbackHostsOfInvalidRequestAreNotLookedUp(boolean renewal) throws Exception {
        List<String> hosts = new ArrayList<>();
        ReceivingSubscribe protocol = createProtocol(hosts, "a.invalid");
        if (renewal) {
            protocol.getInputMessage().getHeaders().add(UpnpHeader.Type.SID, new SubscriptionIdHeader("uuid:1"));
        } else {
            protocol.getInputMessage().getHeaders().remove(UpnpHeader.Type.NT.getHttpName());
        }
        protocol.run();

        assertEquals(renewal ? 400 : 412, protocol.getOutputMessage().getOperation().getStatusCode());
        assertEquals(List.of(), hosts);
    }

    @Test
    void concurrentLookupsOfCallbackHostsAreLimited() throws Exception {
        CountDownLatch lookups = new CountDownLatch(MAX_CALLBACK_NAME_LOOKUPS);
        CountDownLatch answer = new CountDownLatch(1);
        ExecutorService executor = Executors.newCachedThreadPool();
        try {
            List<Future<Integer>> pending = new ArrayList<>();
            for (int i = 0; i < MAX_CALLBACK_NAME_LOOKUPS; i++) {
                ReceivingSubscribe protocol = new ReceivingSubscribe(upnpService, createRequest("slow.invalid")) {
                    @Override
                    protected InetAddress getCallbackAddress(String host) throws UnknownHostException {
                        lookups.countDown();
                        try {
                            assertTrue(answer.await(30, TimeUnit.SECONDS));
                        } catch (InterruptedException e) {
                            throw new UnknownHostException(host);
                        }
                        return InetAddress.getByName("192.168.1.20");
                    }
                };
                pending.add(executor.submit(() -> {
                    protocol.run();
                    return protocol.getOutputMessage().getOperation().getStatusCode();
                }));
            }
            assertTrue(lookups.await(30, TimeUnit.SECONDS));

            List<String> hosts = new ArrayList<>();
            ReceivingSubscribe name = createProtocol(hosts, "other.invalid");
            name.run();
            assertEquals(500, name.getOutputMessage().getOperation().getStatusCode());
            assertEquals(List.of(), hosts);

            // Android looks up an address with an unknown zone ID like a name
            ReceivingSubscribe zone = createProtocol(hosts, "[fe80::1%25zone]");
            zone.run();
            assertEquals(500, zone.getOutputMessage().getOperation().getStatusCode());
            assertEquals(List.of(), hosts);

            // Any other address needs no lookup
            for (String host : List.of("192.168.1.20", "[fe80::1]")) {
                ReceivingSubscribe address = createProtocol(host);
                address.run();
                assertEquals(200, address.getOutputMessage().getOperation().getStatusCode());
            }

            answer.countDown();
            for (Future<Integer> status : pending) {
                assertEquals(200, status.get(30, TimeUnit.SECONDS));
            }
            name = createProtocol(hosts, "other.invalid");
            name.run();
            assertEquals(200, name.getOutputMessage().getOperation().getStatusCode());
        } finally {
            answer.countDown();
            executor.shutdownNow();
        }
    }

    private String subscribeWithPendingInitialEvent() throws Exception {
        ReceivingSubscribe protocol = createProtocol("192.168.1.20");
        protocol.run();
        protocol.responseSent(protocol.getOutputMessage());
        assertEquals(1, initialEvents.size());
        return getSubscriptionId(protocol);
    }

    private static String getSubscriptionId(ReceivingSubscribe protocol) {
        return protocol.getOutputMessage().getHeaders().getFirstHeader(UpnpHeader.Type.SID, SubscriptionIdHeader.class)
                .getValue();
    }

    private void fireChanges(int count) {
        for (int i = 0; i < count; i++) {
            service.getManager().getPropertyChangeSupport().firePropertyChange("Status", false, true);
        }
    }

    private ReceivingSubscribe createProtocol(String... hosts) throws Exception {
        return new ReceivingSubscribe(upnpService, createRequest(hosts));
    }

    private ReceivingSubscribe createProtocol(List<String> lookedUp, String... hosts) throws Exception {
        return new ReceivingSubscribe(upnpService, createRequest(hosts)) {
            @Override
            protected InetAddress getCallbackAddress(String host) throws UnknownHostException {
                lookedUp.add(host);
                return InetAddress.getByName("192.168.1.20");
            }
        };
    }

    private StreamRequestMessage createRequest(String... hosts) throws Exception {
        StreamRequestMessage request = new StreamRequestMessage(UpnpRequest.Method.SUBSCRIBE,
                upnpService.getConfiguration().getNamespace().getEventSubscriptionPath(service));
        List<URL> urls = new ArrayList<>();
        for (String host : hosts) {
            urls.add(new URL("http://" + host + ":8081/"));
        }
        request.getHeaders().add(UpnpHeader.Type.CALLBACK, new CallbackHeader(urls));
        request.getHeaders().add(UpnpHeader.Type.NT, new NTEventHeader());
        return request;
    }
}
