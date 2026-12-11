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
package org.jupnp.protocol;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.jupnp.binding.xml.DescriptorBindingException;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.ValidationException;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.header.ContentTypeHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.types.UDN;
import org.jupnp.transport.RouterException;

/**
 * Tests that RetrieveRemoteDescriptors stops requesting service descriptors from a device that does not
 * answer them, instead of waiting for the request timeout once per listed service. A device that answers
 * them is still described in one pass.
 */
class RetrieveRemoteDescriptorsUnresponsiveDeviceTest {

    private static final String UDN_STRING = "uuid:aaaaaaaa-0000-4000-8000-000000000000";
    private static final int SERVICE_COUNT = 100;
    private static final int REQUEST_TIMEOUT_SECONDS = 10;
    private static final String SERVICE_DESCRIPTOR = "<?xml version=\"1.0\"?>"
            + "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><specVersion><major>1</major><minor>0</minor>"
            + "</specVersion><actionList/><serviceStateTable><stateVariable sendEvents=\"no\"><name>Status</name>"
            + "<dataType>boolean</dataType></stateVariable></serviceStateTable></scpd>";

    @Test
    void stopsStartingRequestsOnceTheServiceBudgetIsUsed() throws Exception {
        String descriptor = createDeviceDescriptor(SERVICE_COUNT);
        AtomicLong nanos = new AtomicLong();

        MockUpnpService upnpService = new MockUpnpService() {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public StreamResponseMessage getStreamResponseMessage(StreamRequestMessage request) {
                        if (!request.getUri().getPath().equals("/desc.xml")) {
                            nanos.addAndGet(TimeUnit.SECONDS.toNanos(10));
                            return null;
                        }
                        StreamResponseMessage response = new StreamResponseMessage(
                                new UpnpResponse(UpnpResponse.Status.OK));
                        response.getHeaders().add(UpnpHeader.Type.CONTENT_TYPE, new ContentTypeHeader());
                        response.setBody(descriptor);
                        return response;
                    }
                };
            }
        };
        upnpService.startup();

        RemoteDevice device = new RemoteDevice(new RemoteDeviceIdentity(UDN.valueOf(UDN_STRING), 1800,
                URI.create("http://10.99.0.1:9000/desc.xml").toURL(), null, null));
        new RetrieveRemoteDescriptors(upnpService, device) {
            @Override
            protected long nanoTime() {
                return nanos.get();
            }
        }.run();

        // The device descriptor and the first service descriptor, not the other 99
        assertEquals(2, upnpService.getRouter().getSentStreamRequestMessages().size());

        // The partially described device is still added to the registry, as before
        RemoteDevice registered = upnpService.getRegistry().getRemoteDevice(UDN.valueOf(UDN_STRING), true);
        assertNotNull(registered);
        assertEquals(1, registered.getDescriptorRetry().nextServiceIndex);
    }

    @Test
    void responsiveDeviceWithManyServicesIsDescribedInOnePass() throws Exception {
        MockUpnpService upnpService = startUpnpServiceAnswering(createDeviceDescriptor(40), UpnpResponse.Status.OK);
        try {
            describeWithoutDelay(upnpService);

            // The device descriptor and every service descriptor
            assertEquals(41, upnpService.getRouter().getSentStreamRequestMessages().size());
            RemoteDevice registered = upnpService.getRegistry().getRemoteDevice(UDN.valueOf(UDN_STRING), true);
            assertNotNull(registered);
            assertEquals(40, registered.getServices().length);
            assertNull(registered.getDescriptorRetry());
        } finally {
            upnpService.shutdown();
        }
    }

    @Test
    void passEndsAfterManyRequestsFailedWithoutDelay() throws Exception {
        MockUpnpService upnpService = startUpnpServiceAnswering(createDeviceDescriptor(40),
                UpnpResponse.Status.NOT_FOUND);
        try {
            describeWithoutDelay(upnpService);

            // The device descriptor and the first 32 service descriptors
            assertEquals(33, upnpService.getRouter().getSentStreamRequestMessages().size());
            RemoteDevice registered = upnpService.getRegistry().getRemoteDevice(UDN.valueOf(UDN_STRING), true);
            assertNotNull(registered);
            assertEquals(32, registered.getDescriptorRetry().nextServiceIndex);
        } finally {
            upnpService.shutdown();
        }
    }

    @Test
    void descriptorJobsCannotUseEveryProtocolWorker() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        ExecutorService executor = Executors.newFixedThreadPool(5);
        CountDownLatch fourStarted = new CountDownLatch(4);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger started = new AtomicInteger();
        try {
            for (int i = 0; i < 4; i++) {
                executor.submit(blockedRetrieval(upnpService, i, fourStarted, release, started));
            }
            assertTrue(fourStarted.await(3, TimeUnit.SECONDS));

            // This is also true for jobs with just a device descriptor and no service list yet.
            CountDownLatch fifthStarted = new CountDownLatch(1);
            Runnable fifth = blockedRetrieval(upnpService, 4, fifthStarted, release, started);
            executor.submit(fifth).get(2, TimeUnit.SECONDS);
            assertEquals(4, started.get());

            // The job that could not start is deferred, not dropped: it runs as soon as a slot is free
            release.countDown();
            assertTrue(fifthStarted.await(10, TimeUnit.SECONDS));
            assertEquals(5, started.get());
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS));
            upnpService.shutdown();
        }
    }

    @Test
    void failedServiceBindingDoesNotDiscardOtherServicesInThePass() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        RemoteDevice prototype = new RemoteDevice(new RemoteDeviceIdentity(UDN.valueOf(UDN_STRING), 1800,
                URI.create("http://localhost/desc.xml").toURL(), null, null));
        List<URI> attempted = new ArrayList<>();
        try {
            new RetrieveRemoteDescriptors(upnpService, prototype) {
                @Override
                protected void describe() throws RouterException {
                    describe(createDeviceDescriptor(3));
                }

                @Override
                protected RemoteService describeService(RemoteService service)
                        throws DescriptorBindingException, ValidationException {
                    attempted.add(service.getDescriptorURI());
                    if (service.getDescriptorURI().getPath().equals("/scpd1.xml")) {
                        throw new DescriptorBindingException("Service document unavailable");
                    }
                    return service.getDevice().newInstance(service.getServiceType(), service.getServiceId(),
                            service.getDescriptorURI(), service.getControlURI(), service.getEventSubscriptionURI(),
                            null, null);
                }
            }.run();

            assertEquals(List.of(URI.create("/scpd0.xml"), URI.create("/scpd1.xml"), URI.create("/scpd2.xml")),
                    attempted);
            RemoteDevice registered = upnpService.getRegistry().getRemoteDevice(prototype.getIdentity().getUdn(), true);
            assertNotNull(registered);
            assertEquals(2, registered.getServices().length);
            assertEquals(2, registered.getDescriptorRetry().describedServices);
        } finally {
            upnpService.shutdown();
        }
    }

    @Test
    void passContinuesAfterOneRequestUsedItsWholeTimeout() throws Exception {
        MockUpnpService upnpService = upnpServiceWithRequestTimeout(REQUEST_TIMEOUT_SECONDS);
        upnpService.startup();
        try {
            List<URI> attempted = describeWithUnresponsiveServices(upnpService, 12, List.of("/scpd1.xml"));

            assertEquals(12, attempted.size());
            RemoteDevice registered = upnpService.getRegistry().getRemoteDevice(UDN.valueOf(UDN_STRING), true);
            assertNotNull(registered);
            assertEquals(11, registered.getServices().length);
            assertEquals(11, registered.getDescriptorRetry().describedServices);
        } finally {
            upnpService.shutdown();
        }
    }

    @Test
    void passEndsAfterSeveralRequestsUsedTheirWholeTimeout() throws Exception {
        MockUpnpService upnpService = upnpServiceWithRequestTimeout(REQUEST_TIMEOUT_SECONDS);
        upnpService.startup();
        try {
            List<String> unresponsive = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                unresponsive.add("/scpd" + i + ".xml");
            }
            List<URI> attempted = describeWithUnresponsiveServices(upnpService, 12, unresponsive);

            assertEquals(List.of(URI.create("/scpd0.xml"), URI.create("/scpd1.xml"), URI.create("/scpd2.xml")),
                    attempted);
            RemoteDevice registered = upnpService.getRegistry().getRemoteDevice(UDN.valueOf(UDN_STRING), true);
            assertNotNull(registered);
            assertEquals(3, registered.getDescriptorRetry().nextServiceIndex);
        } finally {
            upnpService.shutdown();
        }
    }

    /**
     * @return A started service whose device descriptor requests get the given descriptor, and whose service
     *         descriptor requests get the given status, with a service descriptor if it is OK.
     */
    private static MockUpnpService startUpnpServiceAnswering(String deviceDescriptor,
            UpnpResponse.Status serviceStatus) {
        MockUpnpService upnpService = new MockUpnpService() {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public StreamResponseMessage getStreamResponseMessage(StreamRequestMessage request) {
                        boolean device = request.getUri().getPath().equals("/desc.xml");
                        StreamResponseMessage response = new StreamResponseMessage(
                                new UpnpResponse(device ? UpnpResponse.Status.OK : serviceStatus));
                        if (device || serviceStatus == UpnpResponse.Status.OK) {
                            response.getHeaders().add(UpnpHeader.Type.CONTENT_TYPE, new ContentTypeHeader());
                            response.setBody(device ? deviceDescriptor : SERVICE_DESCRIPTOR);
                        }
                        return response;
                    }
                };
            }
        };
        upnpService.startup();
        return upnpService;
    }

    /**
     * Runs one pass in which no time passes, so only the number of requests could end it early.
     */
    private static void describeWithoutDelay(MockUpnpService upnpService) throws Exception {
        RemoteDevice device = new RemoteDevice(new RemoteDeviceIdentity(UDN.valueOf(UDN_STRING), 1800,
                URI.create("http://10.99.0.1:9000/desc.xml").toURL(), null, null));
        new RetrieveRemoteDescriptors(upnpService, device) {
            @Override
            protected long nanoTime() {
                return 0;
            }
        }.run();
    }

    private static MockUpnpService upnpServiceWithRequestTimeout(int timeoutSeconds) {
        return new MockUpnpService() {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public int getStreamRequestTimeoutSeconds() {
                        return timeoutSeconds;
                    }
                };
            }
        };
    }

    /**
     * Runs one pass in which a request for one of the given descriptors gets no response before the request
     * timeout, and returns the descriptors that were requested.
     */
    private static List<URI> describeWithUnresponsiveServices(MockUpnpService upnpService, int serviceCount,
            List<String> unresponsive) throws Exception {
        RemoteDevice prototype = new RemoteDevice(new RemoteDeviceIdentity(UDN.valueOf(UDN_STRING), 1800,
                URI.create("http://localhost/desc.xml").toURL(), null, null));
        AtomicLong nanos = new AtomicLong();
        List<URI> attempted = new ArrayList<>();
        new RetrieveRemoteDescriptors(upnpService, prototype) {
            @Override
            protected long nanoTime() {
                return nanos.get();
            }

            @Override
            protected void describe() throws RouterException {
                describe(createDeviceDescriptor(serviceCount));
            }

            @Override
            protected RemoteService describeService(RemoteService service) throws ValidationException {
                attempted.add(service.getDescriptorURI());
                if (unresponsive.contains(service.getDescriptorURI().getPath())) {
                    nanos.addAndGet(TimeUnit.SECONDS.toNanos(REQUEST_TIMEOUT_SECONDS));
                    return null;
                }
                return service.getDevice().newInstance(service.getServiceType(), service.getServiceId(),
                        service.getDescriptorURI(), service.getControlURI(), service.getEventSubscriptionURI(), null,
                        null);
            }
        }.run();
        return attempted;
    }

    private static Runnable blockedRetrieval(MockUpnpService service, int number, CountDownLatch started,
            CountDownLatch release, AtomicInteger count) throws Exception {
        RemoteDevice device = new RemoteDevice(new RemoteDeviceIdentity(new UDN("device-" + number), 1800,
                URI.create("http://127.0.0.1/descriptor-" + number).toURL(), null, null));
        return new RetrieveRemoteDescriptors(service, device) {
            @Override
            protected void describe() {
                count.incrementAndGet();
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
    }

    private static String createDeviceDescriptor(int serviceCount) {
        StringBuilder services = new StringBuilder();
        for (int i = 0; i < serviceCount; i++) {
            services.append("<service><serviceType>urn:schemas-upnp-org:service:Svc").append(i)
                    .append(":1</serviceType><serviceId>urn:upnp-org:serviceId:Svc").append(i)
                    .append("</serviceId><SCPDURL>/scpd").append(i)
                    .append(".xml</SCPDURL><controlURL>/control</controlURL><eventSubURL>/event</eventSubURL></service>");
        }
        return "<?xml version=\"1.0\"?><root xmlns=\"urn:schemas-upnp-org:device-1-0\">"
                + "<specVersion><major>1</major><minor>0</minor></specVersion><device>"
                + "<deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType><friendlyName>Hub</friendlyName>"
                + "<manufacturer>M</manufacturer><modelName>Hub</modelName><UDN>" + UDN_STRING + "</UDN><serviceList>"
                + services + "</serviceList></device></root>";
    }
}
