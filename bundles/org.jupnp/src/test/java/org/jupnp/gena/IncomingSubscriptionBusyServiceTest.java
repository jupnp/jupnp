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

import java.net.URL;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.jupnp.UpnpService;
import org.jupnp.binding.annotations.AnnotationLocalServiceBinder;
import org.jupnp.data.SampleData;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.DefaultServiceManager;
import org.jupnp.model.Namespace;
import org.jupnp.model.gena.LocalGENASubscription;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.header.CallbackHeader;
import org.jupnp.model.message.header.NTEventHeader;
import org.jupnp.model.message.header.SubscriptionIdHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;
import org.jupnp.protocol.ProtocolFactory;
import org.jupnp.protocol.sync.ReceivingSubscribe;
import org.jupnp.protocol.sync.ReceivingUnsubscribe;
import org.jupnp.protocol.sync.SendingEvent;
import org.jupnp.transport.spi.UpnpStream;
import org.jupnp.util.URIUtil;

/**
 * A subscriber which has been told "200 OK" must get its events, whatever the service is doing when the transport
 * reports the response as sent. If that is not possible, the subscription must not stay behind half established.
 */
class IncomingSubscriptionBusyServiceTest {

    @Test
    void subscriptionEstablishedWhileActionHoldsServiceLock() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice device = GenaSampleData.createTestDevice(GenaSampleData.LocalTestService.class);
        upnpService.getRegistry().addDevice(device);
        LocalService<?> service = SampleData.getFirstService(device);

        ReceivingSubscribe subscribeProt = new ReceivingSubscribe(upnpService,
                createSubscribeRequestMessage(upnpService, service));
        subscribeProt.run();
        assertEquals(UpnpResponse.Status.OK.getStatusCode(),
                subscribeProt.getOutputMessage().getOperation().getStatusCode());

        // An action starts when the response has been prepared and is still executing when it has been sent
        CountDownLatch actionDone = new CountDownLatch(1);
        Thread action = startAction(service, actionDone);
        try {
            assertDoesNotThrow(() -> subscribeProt.responseSent(subscribeProt.getOutputMessage()));
        } finally {
            actionDone.countDown();
            action.join();
        }

        // The initial event
        assertEquals(1, upnpService.getRouter().getSentStreamRequestMessages().size());

        // The subscription listens to state changes of the service
        service.getManager().getPropertyChangeSupport().firePropertyChange("Status", false, true);
        assertEquals(2, upnpService.getRouter().getSentStreamRequestMessages().size());
    }

    @Test
    void newSubscriptionWaitsForServiceLockOnce() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        // Reentrant acquisitions are not counted, they don't have to wait for an executing action
        AtomicInteger lockAcquisitions = new AtomicInteger();
        LocalService<GenaSampleData.LocalTestService> service = new AnnotationLocalServiceBinder()
                .read(GenaSampleData.LocalTestService.class);
        service.setManager(new DefaultServiceManager<>(service, GenaSampleData.LocalTestService.class) {
            @Override
            protected void lock() {
                if (!lock.isHeldByCurrentThread()) {
                    lockAcquisitions.incrementAndGet();
                }
                super.lock();
            }
        });
        upnpService.getRegistry().addDevice(GenaSampleData.createTestDevice(service));

        ReceivingSubscribe subscribeProt = new ReceivingSubscribe(upnpService,
                createSubscribeRequestMessage(upnpService, service));
        subscribeProt.run();
        assertEquals(UpnpResponse.Status.OK.getStatusCode(),
                subscribeProt.getOutputMessage().getOperation().getStatusCode());
        assertEquals(1, lockAcquisitions.get());

        subscribeProt.responseSent(subscribeProt.getOutputMessage());
        assertEquals(1, upnpService.getRouter().getSentStreamRequestMessages().size());
        assertEquals(1, lockAcquisitions.get());
    }

    @Test
    void subscriptionEndedWhileActionHoldsServiceLock() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();

        LocalDevice device = GenaSampleData.createTestDevice(GenaSampleData.LocalTestService.class);
        upnpService.getRegistry().addDevice(device);
        LocalService<?> service = SampleData.getFirstService(device);

        ReceivingSubscribe subscribeProt = new ReceivingSubscribe(upnpService,
                createSubscribeRequestMessage(upnpService, service));
        subscribeProt.run();
        subscribeProt.responseSent(subscribeProt.getOutputMessage());
        assertEquals(1, upnpService.getRouter().getSentStreamRequestMessages().size());
        String subscriptionId = subscribeProt.getOutputMessage().getHeaders()
                .getFirstHeader(UpnpHeader.Type.SID, SubscriptionIdHeader.class).getValue();

        StreamRequestMessage unsubscribeRequestMessage = new StreamRequestMessage(UpnpRequest.Method.UNSUBSCRIBE,
                upnpService.getConfiguration().getNamespace().getEventSubscriptionPath(service));
        unsubscribeRequestMessage.getHeaders().add(UpnpHeader.Type.SID, new SubscriptionIdHeader(subscriptionId));
        ReceivingUnsubscribe unsubscribeProt = new ReceivingUnsubscribe(upnpService, unsubscribeRequestMessage);

        CountDownLatch actionDone = new CountDownLatch(1);
        Thread action = startAction(service, actionDone);
        try {
            unsubscribeProt.run();
        } finally {
            actionDone.countDown();
            action.join();
        }
        assertEquals(UpnpResponse.Status.OK.getStatusCode(),
                unsubscribeProt.getOutputMessage().getOperation().getStatusCode());

        // The subscription no longer listens to state changes of the service
        service.getManager().getPropertyChangeSupport().firePropertyChange("Status", false, true);
        assertEquals(1, upnpService.getRouter().getSentStreamRequestMessages().size());
    }

    @Test
    void subscriptionDiscardedIfEstablishingFailsAfterResponseSent() throws Exception {
        // The initial event can't be prepared
        AtomicBoolean failing = new AtomicBoolean(true);
        MockUpnpService upnpService = new MockUpnpService() {
            @Override
            protected ProtocolFactory createProtocolFactory(UpnpService service, boolean sendsAlive) {
                return new MockProtocolFactory(service, sendsAlive) {
                    @Override
                    public SendingEvent createSendingEvent(LocalGENASubscription subscription) {
                        if (failing.get()) {
                            throw new IllegalStateException("Can't prepare event");
                        }
                        return super.createSendingEvent(subscription);
                    }
                };
            }
        };
        upnpService.startup();

        LocalDevice device = GenaSampleData.createTestDevice(GenaSampleData.LocalTestService.class);
        upnpService.getRegistry().addDevice(device);
        LocalService<?> service = SampleData.getFirstService(device);

        TestUpnpStream stream = new TestUpnpStream(upnpService.getProtocolFactory());
        StreamResponseMessage responseMessage = stream.process(createSubscribeRequestMessage(upnpService, service));
        assertEquals(UpnpResponse.Status.OK.getStatusCode(), responseMessage.getOperation().getStatusCode());
        String subscriptionId = responseMessage.getHeaders()
                .getFirstHeader(UpnpHeader.Type.SID, SubscriptionIdHeader.class).getValue();
        assertNotNull(upnpService.getRegistry().getLocalSubscription(subscriptionId));

        // A transport reports the response as sent, that must not fail whatever the protocol does
        assertDoesNotThrow(() -> stream.sent(responseMessage));

        // The subscriber finds out with its renewal, and the subscription no longer listens to state changes
        assertNull(upnpService.getRegistry().getLocalSubscription(subscriptionId));
        failing.set(false);
        service.getManager().getPropertyChangeSupport().firePropertyChange("Status", false, true);
        assertEquals(0, upnpService.getRouter().getSentStreamRequestMessages().size());
    }

    private StreamRequestMessage createSubscribeRequestMessage(UpnpService upnpService, LocalService<?> service) {
        Namespace ns = upnpService.getConfiguration().getNamespace();
        URL callbackURL = URIUtil.createAbsoluteURL(SampleData.getLocalBaseURL(), ns.getEventCallbackPath(service));

        StreamRequestMessage subscribeRequestMessage = new StreamRequestMessage(UpnpRequest.Method.SUBSCRIBE,
                ns.getEventSubscriptionPath(service));
        subscribeRequestMessage.getHeaders().add(UpnpHeader.Type.CALLBACK, new CallbackHeader(callbackURL));
        subscribeRequestMessage.getHeaders().add(UpnpHeader.Type.NT, new NTEventHeader());
        return subscribeRequestMessage;
    }

    /**
     * Starts an action which holds the lock of the service manager until the given latch is counted down.
     */
    private Thread startAction(LocalService<?> service, CountDownLatch actionDone) throws InterruptedException {
        CountDownLatch actionRunning = new CountDownLatch(1);
        Thread action = new Thread(() -> {
            try {
                service.getManager().execute(manager -> {
                    actionRunning.countDown();
                    actionDone.await();
                });
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        action.start();
        actionRunning.await();
        return action;
    }

    private static class TestUpnpStream extends UpnpStream {

        TestUpnpStream(ProtocolFactory protocolFactory) {
            super(protocolFactory);
        }

        @Override
        public void run() {
            // Not used, the test is the transport
        }

        void sent(StreamResponseMessage responseMessage) {
            responseSent(responseMessage);
        }
    }
}
