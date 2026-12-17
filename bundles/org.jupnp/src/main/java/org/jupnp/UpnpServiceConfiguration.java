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
package org.jupnp;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;

import org.jupnp.binding.xml.DeviceDescriptorBinder;
import org.jupnp.binding.xml.ServiceDescriptorBinder;
import org.jupnp.model.Constants;
import org.jupnp.model.Namespace;
import org.jupnp.model.message.UpnpHeaders;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.types.ServiceType;
import org.jupnp.transport.spi.DatagramIO;
import org.jupnp.transport.spi.DatagramProcessor;
import org.jupnp.transport.spi.GENAEventProcessor;
import org.jupnp.transport.spi.MulticastReceiver;
import org.jupnp.transport.spi.NetworkAddressFactory;
import org.jupnp.transport.spi.SOAPActionProcessor;
import org.jupnp.transport.spi.StreamClient;
import org.jupnp.transport.spi.StreamServer;

/**
 * Shared configuration data of the UPnP stack..
 * <p>
 * This interface offers methods for retrieval of configuration data by the
 * {@link org.jupnp.transport.Router} and the {@link org.jupnp.registry.Registry},
 * as well as other parts of the UPnP stack.
 * </p>
 * <p>
 * You can re-use this interface if you implement a subclass of {@link UpnpServiceImpl} or
 * if you create a new implementation of {@link UpnpService}.
 * </p>
 *
 * @author Christian Bauer
 */
public interface UpnpServiceConfiguration {

    /**
     * @return A new instance of the {@link org.jupnp.transport.spi.NetworkAddressFactory} interface.
     */
    NetworkAddressFactory createNetworkAddressFactory();

    /**
     * @return The shared implementation of {@link org.jupnp.transport.spi.DatagramProcessor}.
     */
    DatagramProcessor getDatagramProcessor();

    /**
     * @return The shared implementation of {@link org.jupnp.transport.spi.SOAPActionProcessor}.
     */
    SOAPActionProcessor getSoapActionProcessor();

    /**
     * @return The shared implementation of {@link org.jupnp.transport.spi.GENAEventProcessor}.
     */
    GENAEventProcessor getGenaEventProcessor();

    /**
     * @return A new instance of the {@link org.jupnp.transport.spi.StreamClient} interface.
     */
    StreamClient createStreamClient();

    /**
     * @param networkAddressFactory The configured {@link org.jupnp.transport.spi.NetworkAddressFactory}.
     * @return A new instance of the {@link org.jupnp.transport.spi.MulticastReceiver} interface.
     */
    MulticastReceiver createMulticastReceiver(NetworkAddressFactory networkAddressFactory);

    /**
     * @param networkAddressFactory The configured {@link org.jupnp.transport.spi.NetworkAddressFactory}.
     * @return A new instance of the {@link org.jupnp.transport.spi.DatagramIO} interface.
     */
    DatagramIO createDatagramIO(NetworkAddressFactory networkAddressFactory);

    /**
     * @param networkAddressFactory The configured {@link org.jupnp.transport.spi.NetworkAddressFactory}.
     * @return A new instance of the {@link org.jupnp.transport.spi.StreamServer} interface.
     */
    StreamServer createStreamServer(NetworkAddressFactory networkAddressFactory);

    /**
     * @return The executor which runs the listening background threads for multicast datagrams.
     */
    Executor getMulticastReceiverExecutor();

    /**
     * @return The executor which runs the listening background threads for unicast datagrams.
     */
    Executor getDatagramIOExecutor();

    /**
     * @return The executor which runs the listening background threads for HTTP requests.
     */
    ExecutorService getStreamServerExecutorService();

    /**
     * @return The shared implementation of {@link org.jupnp.binding.xml.DeviceDescriptorBinder} for the UPnP 1.0 Device
     *         Architecture..
     */
    DeviceDescriptorBinder getDeviceDescriptorBinderUDA10();

    /**
     * @return The shared implementation of {@link org.jupnp.binding.xml.ServiceDescriptorBinder} for the UPnP 1.0
     *         Device Architecture..
     */
    ServiceDescriptorBinder getServiceDescriptorBinderUDA10();

    /**
     * Returns service types that can be handled by this UPnP stack, all others will be ignored.
     * <p>
     * Return <code>null</code> to completely disable remote device and service discovery.
     * All incoming notifications and search responses will then be dropped immediately.
     * This is mostly useful in applications that only provide services with no (remote)
     * control point functionality.
     * </p>
     * <p>
     * Note that a discovered service type with version 2 or 3 will match an exclusive
     * service type with version 1. UPnP services are required to be backwards
     * compatible, version 2 is a superset of version 1, and version 3 is a superset
     * of version 2, etc.
     * </p>
     *
     * @return An array of service types that are exclusively discovered, no other service will
     *         be discovered. A <code>null</code> return value will disable discovery!
     *         An empty array means all services will be discovered.
     */
    ServiceType[] getExclusiveServiceTypes();

    /**
     * @return The time in milliseconds to wait between each registry maintenance operation.
     */
    int getRegistryMaintenanceIntervalMillis();

    /**
     * Optional setting for flooding alive NOTIFY messages for local devices.
     * <p>
     * Use this to advertise local devices at the specified interval, independent of its
     * {@link org.jupnp.model.meta.DeviceIdentity#maxAgeSeconds} value. Note
     * that this will increase network traffic.
     * </p>
     * <p>
     * Some control points (XBMC and other Platinum UPnP SDK based devices, OPPO-93) seem
     * to not properly receive SSDP M-SEARCH replies sent by jUPnP, but will handle NOTIFY
     * alive messages just fine.
     * </p>
     *
     * @return The time in milliseconds for ALIVE message intervals, set to <code>0</code> to disable
     */
    int getAliveIntervalMillis();

    /**
     * Ignore the received event subscription timeout from remote control points.
     * <p>
     * Some control points have trouble renewing subscriptions properly; enabling this option
     * in conjunction with a high value for
     * {@link org.jupnp.model.UserConstants#DEFAULT_SUBSCRIPTION_DURATION_SECONDS}
     * ensures that your devices will not disappear on such control points.
     * </p>
     *
     * @return <code>true</code> if the timeout in incoming event subscriptions should be ignored
     *         and the default value ({@link org.jupnp.model.UserConstants#DEFAULT_SUBSCRIPTION_DURATION_SECONDS})
     *         should be used instead.
     *
     */
    boolean isReceivedSubscriptionTimeoutIgnored();

    /**
     * Returns the time in seconds a remote device will be registered until it is expired.
     * <p>
     * This setting is useful on systems which do not support multicast networking
     * (Android on HTC phones, for example). On such a system you will not receive messages when a
     * remote device disappears from the network and you will not receive its periodic heartbeat
     * alive messages. Only an initial search response (UDP unicast) has been received from the
     * remote device, with its proposed maximum age. To avoid (early) expiration of the remote
     * device, you can override its maxium age with this configuration setting, ignoring the
     * initial maximum age sent by the device. You most likely want to return
     * <code>0</code> in this case, so that the remote device is never expired unless you
     * manually remove it from the {@link org.jupnp.registry.Registry}. You typically remove
     * the device when an action or GENA subscription request to the remote device failed.
     * </p>
     *
     * @return <code>null</code> (the default) to accept the remote device's proposed maximum age (limited to
     *         {@link org.jupnp.model.Constants#MAX_ADVERTISEMENT_AGE_SECONDS}), or <code>0</code> for unlimited
     *         age, or a value in seconds.
     */
    Integer getRemoteDeviceMaxAgeSeconds();

    /**
     * Returns the maximum number of remote root devices the {@link org.jupnp.registry.Registry} will hold.
     * <p>
     * Any host on the network can announce any number of devices. Once this many remote devices are
     * registered, further discovered devices are not added until registered devices expire or are removed.
     * </p>
     *
     * @return The maximum number of registered remote root devices, defaults to 1000.
     */
    default int getRemoteDeviceMaxCount() {
        return 1000;
    }

    /**
     * Returns the maximum size of the descriptors of all remote devices the {@link org.jupnp.registry.Registry} will
     * hold together.
     * <p>
     * Any host on the network can announce devices, and their descriptors are kept as long as the devices are
     * registered. Once the descriptors of the registered remote devices reach this size, further discovered devices
     * are not added until registered devices expire or are removed. The size of a device is that of its device and
     * service descriptors, counted like {@link org.jupnp.model.Constants#MAX_DESCRIPTOR_GRAPH_BYTES} in characters,
     * and a registered device takes up to about two bytes of heap per character. Lower this on systems with a small
     * heap.
     * </p>
     *
     * @return The maximum size of the descriptors of all registered remote devices, defaults to a sixteenth of the
     *         maximum heap size, at least four times {@link org.jupnp.model.Constants#MAX_DESCRIPTOR_GRAPH_BYTES}
     *         (16 MiB) and at most 256 MiB.
     */
    default long getRemoteDescriptorsMaxSize() {
        // Runtime.maxMemory() is Long.MAX_VALUE if the heap has no limit
        return Math.max(4L * Constants.MAX_DESCRIPTOR_GRAPH_BYTES,
                Math.min(Runtime.getRuntime().maxMemory() / 16, 256L * 1024 * 1024));
    }

    /**
     * Returns the maximum number of event subscriptions on local services the {@link org.jupnp.registry.Registry}
     * will hold.
     * <p>
     * Any host on the network can subscribe any number of times. Once this many subscriptions are registered,
     * further subscription requests of remote control points are refused until registered subscriptions expire
     * or are cancelled.
     * </p>
     *
     * @return The maximum number of registered subscriptions on local services, defaults to 1000.
     */
    default int getLocalSubscriptionMaxCount() {
        return 1000;
    }

    /**
     * Optional extra headers for device descriptor retrieval HTTP requests.
     * <p>
     * Some devices might require extra headers to recognize your control point, use this
     * method to set these headers. They will be used for every descriptor (XML) retrieval
     * HTTP request by jUPnP. See {@link org.jupnp.model.profile.ClientInfo} for
     * action request messages.
     * </p>
     *
     * @param identity The (so far) discovered identity of the remote device.
     * @return <code>null</code> or extra HTTP headers.
     */
    UpnpHeaders getDescriptorRetrievalHeaders(RemoteDeviceIdentity identity);

    /**
     * Optional extra headers for event subscription (almost HTTP) messages.
     * <p>
     * Some devices might require extra headers to recognize your control point, use this
     * method to set these headers for GENA subscriptions. Note that the headers will
     * not be applied to actual event messages, only subscribe, unsubscribe, and renewal.
     * </p>
     *
     * @return <code>null</code> or extra HTTP headers.
     */
    UpnpHeaders getEventSubscriptionHeaders(RemoteService service);

    /**
     * @return The executor which runs the processing of asynchronous aspects of the UPnP stack (discovery).
     */
    Executor getAsyncProtocolExecutor();

    /**
     * A subscriber of a local service can delay each GENA notification by the request timeout of every callback URL
     * it has given. A configuration should therefore provide an executor of its own for them, separate from the
     * protocol executors and bounded, which reports work it cannot take with a {@link RejectedExecutionException}: the
     * subscription is then removed.
     *
     * @return The executor which sends GENA event notifications to the subscribers of local services, the
     *         {@link #getAsyncProtocolExecutor()} by default.
     */
    default Executor getEventDeliveryExecutor() {
        return getAsyncProtocolExecutor();
    }

    /**
     * Schedule an initial GENA notification on the {@link #getEventDeliveryExecutor()}. Configurations with executors
     * that discard work silently must override this method to report a rejection so the undeliverable subscription
     * can be removed.
     *
     * @throws RejectedExecutionException if the notification cannot be scheduled.
     */
    default void executeInitialEvent(Runnable notification) {
        getEventDeliveryExecutor().execute(notification);
    }

    /**
     * Returns the scheduler which delays the responses to multicast search requests.
     * <p>
     * A device answers a multicast search after a random delay of up to the <em>MX</em> seconds the control point
     * asked for (at most 120 seconds). The delay is waited on this scheduler, which then hands the response to
     * {@link #getAsyncProtocolExecutor()}. If it is a {@link java.util.concurrent.ScheduledThreadPoolExecutor},
     * search requests are ignored while its queue holds 256 tasks. Create it with the other executors of the
     * configuration and shut it down in {@link #shutdown()}, which drops the responses that are still waiting.
     * </p>
     *
     * @return The scheduler for the search responses, or <code>null</code> (the default) to send the search responses
     *         without the random delay.
     */
    default ScheduledExecutorService getSearchResponseScheduler() {
        return null;
    }

    /**
     * @return The executor service which runs the processing of synchronous aspects of the UPnP stack (description,
     *         control, GENA).
     */
    ExecutorService getSyncProtocolExecutorService();

    /**
     * @return An instance of {@link org.jupnp.model.Namespace} for this UPnP stack.
     */
    Namespace getNamespace();

    /**
     * @return The executor which runs the background thread for maintaining the registry.
     */
    Executor getRegistryMaintainerExecutor();

    /**
     * @return The executor which runs the notification threads of registry listeners.
     */
    Executor getRegistryListenerExecutor();

    /**
     * @return The executor which runs the remote listener threads.
     */
    Executor getRemoteListenerExecutor();

    /**
     * Called by the {@link org.jupnp.UpnpService} on shutdown, useful to e.g. shutdown thread pools.
     */
    void shutdown();
}
