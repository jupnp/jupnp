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
package org.jupnp.protocol.async;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.jupnp.UpnpService;
import org.jupnp.model.DiscoveryOptions;
import org.jupnp.model.Location;
import org.jupnp.model.NetworkAddress;
import org.jupnp.model.message.IncomingDatagramMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.discovery.IncomingSearchRequest;
import org.jupnp.model.message.discovery.OutgoingSearchResponse;
import org.jupnp.model.message.discovery.OutgoingSearchResponseDeviceType;
import org.jupnp.model.message.discovery.OutgoingSearchResponseRootDevice;
import org.jupnp.model.message.discovery.OutgoingSearchResponseServiceType;
import org.jupnp.model.message.discovery.OutgoingSearchResponseUDN;
import org.jupnp.model.message.header.DeviceTypeHeader;
import org.jupnp.model.message.header.MXHeader;
import org.jupnp.model.message.header.RootDeviceHeader;
import org.jupnp.model.message.header.STAllHeader;
import org.jupnp.model.message.header.ServiceTypeHeader;
import org.jupnp.model.message.header.UDNHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;
import org.jupnp.model.types.DeviceType;
import org.jupnp.model.types.ServiceType;
import org.jupnp.model.types.UDN;
import org.jupnp.protocol.ReceivingAsync;
import org.jupnp.transport.RouterException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handles reception of search requests, responds for local registered devices.
 * <p>
 * Validates the request and then delays execution by a random time between 0 and the requested
 * <em>MX</em> (maximum 120 seconds). The delay does not occupy a thread of the executor, it is waited on the
 * {@link org.jupnp.UpnpServiceConfiguration#getSearchResponseScheduler()} and execution is scheduled on the
 * {@link org.jupnp.UpnpServiceConfiguration#getAsyncProtocolExecutor()} when the delay has expired. Only delays if
 * there are actually any registered local devices.
 * </p>
 * <p>
 * Extracts the <em>search target</em>, builds and sends the dozens of messages
 * required by the UPnP specification, depending on the search target and what
 * local devices and services are found in the {@link org.jupnp.registry.Registry}.
 * </p>
 *
 * @author Christian Bauer
 */
public class ReceivingSearch extends ReceivingAsync<IncomingSearchRequest> {

    // The number of replies which may wait for their delay at the same time, further search requests are ignored
    private static final int MAX_PENDING_SEARCH_REPLIES = 256;

    private final Logger logger = LoggerFactory.getLogger(ReceivingSearch.class);

    private final boolean LOG_ENABLED = logger.isTraceEnabled();

    protected final Random randomGenerator = new Random();

    public ReceivingSearch(UpnpService upnpService, IncomingDatagramMessage<UpnpRequest> inputMessage) {
        super(upnpService, new IncomingSearchRequest(inputMessage));
    }

    @Override
    protected void execute() throws RouterException {
        if (getUpnpService().getRouter() == null) {
            // TODO: http://mailinglists.945824.n3.nabble.com/rare-NPE-on-start-tp3078213p3142767.html
            logger.trace("Router hasn't completed initialization, ignoring received search message");
            return;
        }

        UpnpHeader searchTarget = getInputMessage().getSearchTarget();

        List<NetworkAddress> activeStreamServers = getUpnpService().getRouter().getSearchResponseStreamServers(
                getInputMessage().getLocalAddress(), getInputMessage().getSourceAddress());
        if (activeStreamServers.isEmpty()) {
            logger.trace("Aborting search response, no active stream servers found (network disabled?)");
            return;
        }

        for (NetworkAddress activeStreamServer : activeStreamServers) {
            sendResponses(searchTarget, activeStreamServer);
        }
    }

    @Override
    public void run() {
        try {
            scheduleExecution();
        } catch (RuntimeException e) {
            executionFailed(e);
        }
    }

    private void scheduleExecution() {
        if (!getInputMessage().isMANSSDPDiscover()) {
            logger.trace("Invalid search request, no or invalid MAN ssdp:discover header: {}", getInputMessage());
            return;
        }

        if (getInputMessage().getSearchTarget() == null) {
            logger.trace("Invalid search request, did not contain ST header: {}", getInputMessage());
            return;
        }

        if (getInputMessage().getUnicastHost() != null) {
            // Only multicast searches require MX and a randomized response delay.
            super.run();
            return;
        }

        Integer mx = getInputMessage().getMX();

        if (mx == null) {
            logger.trace("Invalid search request, did not contain MX header: {}", getInputMessage());
            return;
        }

        // Spec says we should assume "less" if it's 120 or more
        // From the spec, MX should be "greater than or equal to 1"
        // Prevent negative MX to make nextInt() throw IllegalArgumentException below
        if (mx > 120 || mx <= 0) {
            mx = MXHeader.DEFAULT_VALUE;
        }

        // Only wait if there is something to wait for
        if (getUpnpService().getRegistry().getLocalDevices().isEmpty()) {
            super.run();
            return;
        }

        // Do not sleep on the executor thread: a burst of search requests with a large MX would otherwise
        // occupy every thread of the pool for up to MX seconds and stall all other processing
        int delayMillis = randomGenerator.nextInt(mx * 1000);
        logger.trace("Delaying execution by {} milliseconds to avoid flooding with search responses", delayMillis);
        scheduleReply(() -> {
            try {
                getUpnpService().getConfiguration().getAsyncProtocolExecutor().execute(super::run);
            } catch (RejectedExecutionException e) {
                logger.debug("Search reply rejected by protocol executor", e);
            }
        }, delayMillis);
    }

    /**
     * Schedules the reply to a multicast search request on the
     * {@link org.jupnp.UpnpServiceConfiguration#getSearchResponseScheduler()}, it is sent after the delay.
     * <p>
     * The reply is dropped when the scheduler has been shut down, or when it is a
     * {@link ScheduledThreadPoolExecutor} which already holds 256 tasks. Without a scheduler the reply is sent right
     * away.
     * </p>
     *
     * @param reply Hands the reply to the {@link org.jupnp.UpnpServiceConfiguration#getAsyncProtocolExecutor()}.
     * @param delayMillis The random delay in milliseconds, less than the requested <em>MX</em>.
     */
    protected void scheduleReply(Runnable reply, int delayMillis) {
        ScheduledExecutorService scheduler = getUpnpService().getConfiguration().getSearchResponseScheduler();
        if (scheduler == null) {
            reply.run();
            return;
        }
        // Checking the queue and adding to it is one step for all searches answered with this scheduler, so
        // concurrent searches can't exceed the limit
        synchronized (scheduler) {
            if (scheduler instanceof ScheduledThreadPoolExecutor
                    && ((ScheduledThreadPoolExecutor) scheduler).getQueue().size() >= MAX_PENDING_SEARCH_REPLIES) {
                logger.debug("Dropping search request because too many replies are pending");
                return;
            }
            try {
                scheduler.schedule(reply, delayMillis, TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException e) {
                logger.debug("Dropping search request because the search response scheduler has been shut down");
            }
        }
    }

    protected void sendResponses(UpnpHeader searchTarget, NetworkAddress activeStreamServer) throws RouterException {
        if (searchTarget instanceof STAllHeader) {

            sendSearchResponseAll(activeStreamServer);

        } else if (searchTarget instanceof RootDeviceHeader) {

            sendSearchResponseRootDevices(activeStreamServer);

        } else if (searchTarget instanceof UDNHeader) {

            sendSearchResponseUDN((UDN) searchTarget.getValue(), activeStreamServer);

        } else if (searchTarget instanceof DeviceTypeHeader) {

            sendSearchResponseDeviceType((DeviceType) searchTarget.getValue(), activeStreamServer);

        } else if (searchTarget instanceof ServiceTypeHeader) {

            sendSearchResponseServiceType((ServiceType) searchTarget.getValue(), activeStreamServer);

        } else {
            logger.warn("Non-implemented search request target: {}", searchTarget.getClass());
        }
    }

    protected void sendSearchResponseAll(NetworkAddress activeStreamServer) throws RouterException {
        if (LOG_ENABLED) {
            logger.trace("Responding to 'all' search with advertisement messages for all local devices");
        }
        for (LocalDevice localDevice : getUpnpService().getRegistry().getLocalDevices()) {

            if (isAdvertisementDisabled(localDevice)) {
                continue;
            }

            // We are re-using the regular notification messages here but override the NT with the ST header
            if (LOG_ENABLED) {
                logger.trace("Sending root device messages: {}", localDevice);
            }
            List<OutgoingSearchResponse> rootDeviceMsgs = createDeviceMessages(localDevice, activeStreamServer);
            for (OutgoingSearchResponse upnpMessage : rootDeviceMsgs) {
                getUpnpService().getRouter().send(upnpMessage);
            }

            if (localDevice.hasEmbeddedDevices()) {
                for (LocalDevice embeddedDevice : localDevice.findEmbeddedDevices()) {
                    if (isAdvertisementDisabled(embeddedDevice)) {
                        continue;
                    }
                    if (LOG_ENABLED) {
                        logger.trace("Sending embedded device messages: {}", embeddedDevice);
                    }
                    List<OutgoingSearchResponse> embeddedDeviceMsgs = createDeviceMessages(embeddedDevice,
                            activeStreamServer);
                    for (OutgoingSearchResponse upnpMessage : embeddedDeviceMsgs) {
                        getUpnpService().getRouter().send(upnpMessage);
                    }
                }
            }

            List<OutgoingSearchResponse> serviceTypeMsgs = createServiceTypeMessages(localDevice, activeStreamServer);
            if (!serviceTypeMsgs.isEmpty()) {
                if (LOG_ENABLED) {
                    logger.trace("Sending service type messages");
                }
                for (OutgoingSearchResponse upnpMessage : serviceTypeMsgs) {
                    getUpnpService().getRouter().send(upnpMessage);
                }
            }

        }
    }

    protected List<OutgoingSearchResponse> createDeviceMessages(LocalDevice device, NetworkAddress activeStreamServer) {
        List<OutgoingSearchResponse> msgs = new ArrayList<>();

        // See the tables in UDA 1.0 section 1.1.2

        if (device.isRoot()) {
            msgs.add(new OutgoingSearchResponseRootDevice(getInputMessage(),
                    getDescriptorLocation(activeStreamServer, device), device));
        }

        msgs.add(new OutgoingSearchResponseUDN(getInputMessage(), getDescriptorLocation(activeStreamServer, device),
                device));

        msgs.add(new OutgoingSearchResponseDeviceType(getInputMessage(),
                getDescriptorLocation(activeStreamServer, device), device));

        for (OutgoingSearchResponse msg : msgs) {
            prepareOutgoingSearchResponse(msg);
        }

        return msgs;
    }

    protected List<OutgoingSearchResponse> createServiceTypeMessages(LocalDevice device,
            NetworkAddress activeStreamServer) {
        List<OutgoingSearchResponse> msgs = new ArrayList<>();
        Set<ServiceType> advertisedTypes = new LinkedHashSet<>();
        for (LocalService<?> service : device.findServices()) {
            if (!isAdvertisementDisabled(service.getDevice())) {
                advertisedTypes.add(service.getServiceType());
            }
        }
        for (ServiceType serviceType : advertisedTypes) {
            OutgoingSearchResponse message = new OutgoingSearchResponseServiceType(getInputMessage(),
                    getDescriptorLocation(activeStreamServer, device), device, serviceType);
            prepareOutgoingSearchResponse(message);
            msgs.add(message);
        }
        return msgs;
    }

    protected void sendSearchResponseRootDevices(NetworkAddress activeStreamServer) throws RouterException {
        logger.trace("Responding to root device search with advertisement messages for all local root devices");
        for (LocalDevice device : getUpnpService().getRegistry().getLocalDevices()) {

            if (isAdvertisementDisabled(device)) {
                continue;
            }

            OutgoingSearchResponse message = new OutgoingSearchResponseRootDevice(getInputMessage(),
                    getDescriptorLocation(activeStreamServer, device), device);
            prepareOutgoingSearchResponse(message);
            getUpnpService().getRouter().send(message);
        }
    }

    protected void sendSearchResponseUDN(UDN udn, NetworkAddress activeStreamServer) throws RouterException {
        // Only local devices are advertised, don't search the remote devices
        LocalDevice device = getUpnpService().getRegistry().getLocalDevice(udn, false);
        if (device != null) {

            if (isAdvertisementDisabled(device)) {
                return;
            }

            logger.trace("Responding to UDN device search: {}", udn);
            OutgoingSearchResponse message = new OutgoingSearchResponseUDN(getInputMessage(),
                    getDescriptorLocation(activeStreamServer, device), device);
            prepareOutgoingSearchResponse(message);
            getUpnpService().getRouter().send(message);
        }
    }

    protected void sendSearchResponseDeviceType(DeviceType deviceType, NetworkAddress activeStreamServer)
            throws RouterException {
        logger.trace("Responding to device type search: {}", deviceType);
        // Only local devices are advertised. Don't collect all registered devices of that type: the number of remote
        // devices is controlled by other hosts on the network.
        for (LocalDevice localDevice : getUpnpService().getRegistry().getLocalDevices()) {
            for (LocalDevice device : localDevice.findDevices(deviceType)) {

                if (isAdvertisementDisabled(device)) {
                    continue;
                }

                logger.trace("Sending matching device type search result for: {}", device);
                OutgoingSearchResponse message = new OutgoingSearchResponseDeviceType(getInputMessage(),
                        getDescriptorLocation(activeStreamServer, device), device);
                prepareOutgoingSearchResponse(message);
                getUpnpService().getRouter().send(message);
            }
        }
    }

    protected void sendSearchResponseServiceType(ServiceType serviceType, NetworkAddress activeStreamServer)
            throws RouterException {
        logger.trace("Responding to service type search: {}", serviceType);
        // Only local devices are advertised, see above
        for (LocalDevice localDevice : getUpnpService().getRegistry().getLocalDevices()) {
            for (LocalDevice device : localDevice.findDevices(serviceType)) {

                if (isAdvertisementDisabled(device)) {
                    continue;
                }

                logger.trace("Sending matching service type search result: {}", device);
                OutgoingSearchResponse message = new OutgoingSearchResponseServiceType(getInputMessage(),
                        getDescriptorLocation(activeStreamServer, device), device, serviceType);
                prepareOutgoingSearchResponse(message);
                getUpnpService().getRouter().send(message);
            }
        }
    }

    protected Location getDescriptorLocation(NetworkAddress activeStreamServer, LocalDevice device) {
        return new Location(activeStreamServer,
                getUpnpService().getConfiguration().getNamespace().getDescriptorPathString(device));
    }

    protected boolean isAdvertisementDisabled(LocalDevice device) {
        LocalDevice root = device.getRoot();
        DiscoveryOptions options = getUpnpService().getRegistry().getDiscoveryOptions(root.getIdentity().getUdn());
        if (options != null && !options.isAdvertised()) {
            return true;
        }
        if (root == device) {
            return false;
        }
        options = getUpnpService().getRegistry().getDiscoveryOptions(device.getIdentity().getUdn());
        return options != null && !options.isAdvertised();
    }

    /**
     * Override this to edit the outgoing message, e.g. by adding headers.
     */
    protected void prepareOutgoingSearchResponse(OutgoingSearchResponse message) {
    }
}
