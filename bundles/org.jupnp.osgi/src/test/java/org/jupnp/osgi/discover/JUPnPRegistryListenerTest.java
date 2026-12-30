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
package org.jupnp.osgi.discover;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.mock.MockRouter;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.mock.MockUpnpServiceConfiguration;
import org.jupnp.model.gena.RemoteGENASubscription;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.header.SubscriptionIdHeader;
import org.jupnp.model.message.header.TimeoutHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.state.StateVariableValue;
import org.jupnp.model.types.UnsignedIntegerFourBytes;
import org.jupnp.osgi.present.DataAdapter;
import org.jupnp.osgi.util.OSGiContext;
import org.jupnp.protocol.sync.SendingUnsubscribe;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.upnp.UPnPDevice;
import org.osgi.service.upnp.UPnPEventListener;

/**
 * Verifies that the subscriptions for a {@link UPnPEventListener} are established again when they could not be
 * established or were lost while the remote device is still there.
 */
class JUPnPRegistryListenerTest {

    private static final String FIRST_SUBSCRIPTION = "uuid:subscription-1";
    private static final String SECOND_SUBSCRIPTION = "uuid:subscription-2";

    private MockUpnpService upnpService;
    private RemoteDevice device;

    // Whether the device responds to requests, and the new subscriptions it has been asked for
    private boolean deviceResponds = true;
    private final List<StreamRequestMessage> subscribeRequests = new ArrayList<>();

    private final List<String> receivedEvents = new ArrayList<>();

    // What the executor of the control point does with the tasks submitted to it, instead of running them
    private boolean executorRejects;
    private boolean executorRejectsUnsubscribe;
    private List<Runnable> executorKeeps;

    // The registered event listener and the service listener of the tracker that uses it
    private ServiceReference<?> eventListenerReference;
    private ServiceListener eventListenerTracker;

    @BeforeEach
    void setUp() throws Exception {
        upnpService = new MockUpnpService(false, new MockUpnpServiceConfiguration(false, false) {
            @Override
            public ExecutorService getSyncProtocolExecutorService() {
                ExecutorService executor = super.getSyncProtocolExecutorService();
                return new AbstractExecutorService() {
                    @Override
                    public void execute(Runnable task) {
                        if (executorRejects || executorRejectsUnsubscribe && task instanceof SendingUnsubscribe) {
                            throw new RejectedExecutionException("simulated rejection");
                        } else if (executorKeeps != null) {
                            executorKeeps.add(task);
                        } else {
                            executor.execute(task);
                        }
                    }

                    @Override
                    public void shutdown() {
                        executor.shutdown();
                    }

                    @Override
                    public List<Runnable> shutdownNow() {
                        return executor.shutdownNow();
                    }

                    @Override
                    public boolean isShutdown() {
                        return executor.isShutdown();
                    }

                    @Override
                    public boolean isTerminated() {
                        return executor.isTerminated();
                    }

                    @Override
                    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
                        return executor.awaitTermination(timeout, unit);
                    }
                };
            }
        }) {
            @Override
            protected MockRouter createRouter() {
                return new MockRouter(getConfiguration(), getProtocolFactory()) {
                    @Override
                    public StreamResponseMessage getStreamResponseMessage(StreamRequestMessage request) {
                        boolean renewal = request.getHeaders().getFirstHeader(UpnpHeader.Type.SID) != null;
                        if (!renewal) {
                            subscribeRequests.add(request);
                        }
                        if (!deviceResponds) {
                            return null;
                        }
                        StreamResponseMessage response = new StreamResponseMessage(
                                new UpnpResponse(UpnpResponse.Status.OK));
                        UpnpHeader<?> subscriptionId = renewal
                                ? request.getHeaders().getFirstHeader(UpnpHeader.Type.SID)
                                : new SubscriptionIdHeader("uuid:subscription-" + subscribeRequests.size());
                        response.getHeaders().add(UpnpHeader.Type.SID, subscriptionId);
                        response.getHeaders().add(UpnpHeader.Type.TIMEOUT, new TimeoutHeader(1800));
                        return response;
                    }
                };
            }
        };
        upnpService.startup();

        UPnPEventListener eventListener = (deviceId, serviceId, events) -> receivedEvents.add(serviceId);
        new JUPnPRegistryListener(createBundleContext(eventListener), upnpService);

        device = SampleData.createRemoteDevice();
    }

    @Test
    void subscribesAgainAfterFailedRenewal() {
        upnpService.getRegistry().addDevice(device);
        assertEquals(1, subscribeRequests.size());
        RemoteGENASubscription subscription = upnpService.getRegistry().getRemoteSubscription(FIRST_SUBSCRIPTION);
        assertNotNull(subscription);

        // A single renewal request without response ends the subscription
        deviceResponds = false;
        upnpService.getProtocolFactory().createSendingRenewal(subscription).run();
        assertNull(upnpService.getRegistry().getRemoteSubscription(FIRST_SUBSCRIPTION));
        assertEquals(1, subscribeRequests.size());

        // The device is still there and announces itself
        deviceResponds = true;
        upnpService.getRegistry().update(device.getIdentity());
        assertEquals(2, subscribeRequests.size());
        subscription = upnpService.getRegistry().getRemoteSubscription(SECOND_SUBSCRIPTION);
        assertNotNull(subscription);

        // Nothing to make up for anymore
        upnpService.getRegistry().update(device.getIdentity());
        assertEquals(2, subscribeRequests.size());

        List<StateVariableValue> values = new ArrayList<>();
        values.add(new StateVariableValue(subscription.getService().getStateVariable("Status"), true));
        subscription.receive(new UnsignedIntegerFourBytes(0), values);
        assertEquals(List.of(subscription.getService().getServiceId().toString()), receivedEvents);
    }

    @Test
    void subscribesAgainAfterFailedSubscription() {
        deviceResponds = false;
        upnpService.getRegistry().addDevice(device);
        assertEquals(1, subscribeRequests.size());
        assertNull(upnpService.getRegistry().getRemoteSubscription(FIRST_SUBSCRIPTION));

        deviceResponds = true;
        upnpService.getRegistry().update(device.getIdentity());
        assertEquals(2, subscribeRequests.size());
        assertNotNull(upnpService.getRegistry().getRemoteSubscription(SECOND_SUBSCRIPTION));
    }

    @Test
    void doesNotSubscribeAgainWithEveryAnnouncement() {
        deviceResponds = false;
        upnpService.getRegistry().addDevice(device);
        assertEquals(1, subscribeRequests.size());

        upnpService.getRegistry().update(device.getIdentity());
        assertEquals(2, subscribeRequests.size());

        // The messages of one announcement arrive in quick succession
        upnpService.getRegistry().update(device.getIdentity());
        upnpService.getRegistry().update(device.getIdentity());
        assertEquals(2, subscribeRequests.size());
    }

    @Test
    void subscribesAgainAfterRejectedSubmission() {
        deviceResponds = false;
        upnpService.getRegistry().addDevice(device);
        assertEquals(1, subscribeRequests.size());

        // The device announces itself while the executor does not accept the callback
        deviceResponds = true;
        executorRejects = true;
        upnpService.getRegistry().update(device.getIdentity());
        assertEquals(1, subscribeRequests.size());

        // There is still a subscription to make up for when it announces itself the next time
        executorRejects = false;
        upnpService.getRegistry().update(device.getIdentity());
        assertEquals(2, subscribeRequests.size());
        assertNotNull(upnpService.getRegistry().getRemoteSubscription(SECOND_SUBSCRIPTION));
    }

    @Test
    void callbackSubmittedMoreThanOnceSubscribesOnce() {
        deviceResponds = false;
        upnpService.getRegistry().addDevice(device);
        assertEquals(1, subscribeRequests.size());

        deviceResponds = true;
        executorKeeps = new ArrayList<>();
        upnpService.getRegistry().update(device.getIdentity());
        assertEquals(1, executorKeeps.size());
        assertEquals(1, subscribeRequests.size());

        // A callback waiting for its execution still counts as lost and may be submitted again
        Runnable callback = executorKeeps.get(0);
        executorKeeps = null;
        callback.run();
        callback.run();
        assertEquals(2, subscribeRequests.size());
        assertNotNull(upnpService.getRegistry().getRemoteSubscription(SECOND_SUBSCRIPTION));
    }

    @Test
    void endsSubscriptionOfRemovedListener() {
        upnpService.getRegistry().addDevice(device);
        assertNotNull(upnpService.getRegistry().getRemoteSubscription(FIRST_SUBSCRIPTION));

        removeEventListener();
        assertNull(upnpService.getRegistry().getRemoteSubscription(FIRST_SUBSCRIPTION));
        assertEquals(1, countUnsubscribeRequests());

        upnpService.getRegistry().update(device.getIdentity());
        assertEquals(1, subscribeRequests.size());
        assertEquals(1, countUnsubscribeRequests());
    }

    @Test
    void endsSubscriptionOfRemovedListenerAfterRejectedSubmission() {
        upnpService.getRegistry().addDevice(device);
        assertNotNull(upnpService.getRegistry().getRemoteSubscription(FIRST_SUBSCRIPTION));

        // The listener is removed while the executor does not accept the cleanup
        executorRejects = true;
        removeEventListener();
        assertNotNull(upnpService.getRegistry().getRemoteSubscription(FIRST_SUBSCRIPTION));

        // It is made up for when the device announces itself the next time
        executorRejects = false;
        upnpService.getRegistry().update(device.getIdentity());
        assertNull(upnpService.getRegistry().getRemoteSubscription(FIRST_SUBSCRIPTION));
        assertEquals(1, countUnsubscribeRequests());
        assertEquals(1, subscribeRequests.size());
    }

    @Test
    void endsSubscriptionOfRemovedListenerAfterDiscardedSubmission() {
        upnpService.getRegistry().addDevice(device);
        assertNotNull(upnpService.getRegistry().getRemoteSubscription(FIRST_SUBSCRIPTION));

        // The executor accepts the cleanup when the listener is removed, but never runs it
        executorKeeps = new ArrayList<>();
        removeEventListener();
        assertEquals(1, executorKeeps.size());
        assertNotNull(upnpService.getRegistry().getRemoteSubscription(FIRST_SUBSCRIPTION));

        executorKeeps = null;
        upnpService.getRegistry().update(device.getIdentity());
        assertNull(upnpService.getRegistry().getRemoteSubscription(FIRST_SUBSCRIPTION));
        assertEquals(1, countUnsubscribeRequests());
        assertEquals(1, subscribeRequests.size());
    }

    @Test
    void removedListenerDoesNotKeepSubscriptionWhenUnsubscribeIsRejected() {
        upnpService.getRegistry().addDevice(device);
        assertNotNull(upnpService.getRegistry().getRemoteSubscription(FIRST_SUBSCRIPTION));

        // The device cannot be told, but the subscription must neither be renewed nor accept events anymore
        executorRejectsUnsubscribe = true;
        removeEventListener();
        assertNull(upnpService.getRegistry().getRemoteSubscription(FIRST_SUBSCRIPTION));
        assertEquals(0, countUnsubscribeRequests());
    }

    @Test
    void doesNotSubscribeForListenerOfExportedDevice() throws Exception {
        LocalDevice exportedDevice = SampleData.createLocalDevice();
        BundleContext exportingBundle = createProxy(BundleContext.class, (proxy, method,
                args) -> method.getName().equals("createFilter") ? FrameworkUtil.createFilter((String) args[0]) : null);
        OSGiContext osgiContext = new OSGiContext(exportingBundle, upnpService);
        try {
            DataAdapter exportListener = new DataAdapter(exportedDevice.getServices()[0]);
            // Its filter matches the remote device
            new JUPnPRegistryListener(createBundleContext(exportListener), upnpService);
        } finally {
            osgiContext.deactivate();
        }

        // Only the listener of the set up subscribes, also when the device announces itself
        upnpService.getRegistry().addDevice(device);
        upnpService.getRegistry().update(device.getIdentity());
        assertEquals(1, subscribeRequests.size());

        removeEventListener();
        assertEquals(0, countUnsubscribeRequests());
    }

    private void removeEventListener() {
        eventListenerTracker.serviceChanged(new ServiceEvent(ServiceEvent.UNREGISTERING, eventListenerReference));
    }

    private int countUnsubscribeRequests() {
        int count = 0;
        for (StreamRequestMessage request : upnpService.getRouter().getSentStreamRequestMessages()) {
            if (request.getOperation().getMethod() == UpnpRequest.Method.UNSUBSCRIBE) {
                count++;
            }
        }
        return count;
    }

    /**
     * @return a bundle context with a single registered service, the given listener for the events of all services.
     */
    private BundleContext createBundleContext(UPnPEventListener eventListener) throws Exception {
        Filter allDevices = FrameworkUtil.createFilter("(" + UPnPDevice.UDN + "=*)");
        ServiceReference<?> reference = createProxy(ServiceReference.class, (proxy, method, args) -> {
            boolean filter = method.getName().equals("getProperty") && UPnPEventListener.UPNP_FILTER.equals(args[0]);
            return filter ? allDevices : null;
        });
        ServiceRegistration<?> registration = createProxy(ServiceRegistration.class, (proxy, method, args) -> null);
        eventListenerReference = reference;

        return createProxy(BundleContext.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "addServiceListener":
                    eventListenerTracker = (ServiceListener) args[0];
                    return null;
                case "createFilter":
                    return FrameworkUtil.createFilter((String) args[0]);
                case "getServiceReferences":
                    return new ServiceReference<?>[] { reference };
                case "getService":
                    return eventListener;
                case "registerService":
                    return registration;
                default:
                    return null;
            }
        });
    }

    private static <T> T createProxy(Class<T> type, InvocationHandler handler) {
        InvocationHandler objectMethodsHandler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "equals":
                    return proxy == args[0];
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "toString":
                    return type.getSimpleName();
                default:
                    Object result = handler.invoke(proxy, method, args);
                    return result == null && method.getReturnType() == boolean.class ? false : result;
            }
        };
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, objectMethodsHandler));
    }
}
