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

import java.util.ArrayList;
import java.util.Collections;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import org.jupnp.UpnpService;
import org.jupnp.osgi.impl.UPnPDeviceImpl;
import org.jupnp.osgi.impl.UPnPServiceImpl;
import org.jupnp.osgi.present.DataAdapter;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Filter;
import org.osgi.framework.ServiceReference;
import org.osgi.service.upnp.UPnPEventListener;
import org.osgi.service.upnp.UPnPService;
import org.osgi.util.tracker.ServiceTracker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Monitors and handles addition/removal of UPnPEventListeners for a device.
 * <p>
 * A UPnPEventListener can listen to all devices, some devices,
 * some device and some services, etc.
 * </p>
 * <p>
 * When a UPnPEventListener is registered this tracker will
 * determine if the device it represents applies to this
 * listener. If it does this tracker will establish then
 * necessary subscription with the device and relay its
 * events back to the listener via a callback. A listener
 * may have one or more callbacks associated with it.
 * </p>
 * <p>
 * A subscription that could not be established, or that ended
 * because its renewal failed, is established again when the
 * device announces itself the next time.
 * </p>
 *
 * @author Bruce Green
 */
class UPnPEventListenerTracker extends ServiceTracker {

    private final Logger logger = LoggerFactory.getLogger(UPnPEventListenerTracker.class);

    // A device may announce itself often, don't subscribe again to its services more often than this
    private static final long RESUBSCRIBE_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(30);

    private UpnpService upnpService;
    private UPnPDeviceImpl device;
    private final Map<ServiceReference, List<UPnPEventListenerSubscriptionCallback>> listenerCallbacks = new Hashtable<>();
    // The callbacks of removed listeners, as long as their subscriptions are not known to be ended
    private final List<UPnPEventListenerSubscriptionCallback> retiredCallbacks = new CopyOnWriteArrayList<>();
    private volatile long lastResubscribe = System.nanoTime() - RESUBSCRIBE_INTERVAL_NANOS;

    public UPnPEventListenerTracker(BundleContext context, Filter filter, UpnpService upnpService,
            UPnPDeviceImpl device) {
        super(context, filter, null);
        logger.trace("ENTRY {}.{}: {} {} {} {}", this.getClass().getName(), "<init>", context, filter, upnpService,
                device);
        this.upnpService = upnpService;
        this.device = device;
    }

    @Override
    public Object addingService(ServiceReference reference) {
        logger.trace("ENTRY {}.{}: {}", this.getClass().getName(), "addingService", reference);
        final UPnPEventListener listener = (UPnPEventListener) super.addingService(reference);
        if (listener == null) {
            return null;
        }

        Filter filter = (Filter) reference.getProperty(UPnPEventListener.UPNP_FILTER);
        // The listener of an exported device is only for the events of the bundle that exports it, even if its filter
        // also matches the UDN of a remote device
        if (filter != null && !(listener instanceof DataAdapter)) {
            List<UPnPEventListenerSubscriptionCallback> callbacks = new ArrayList<>();
            UPnPServiceImpl[] services = (UPnPServiceImpl[]) device.getServices();
            if (services != null) {
                Dictionary descriptions = device.getDescriptions(null);
                boolean all = filter.match(descriptions);

                if (all) {
                    logger.trace("Matched UPnPEvent listener for device {} service: ALL.",
                            device.getDevice().getIdentity().getUdn().toString());
                }

                for (UPnPServiceImpl service : services) {
                    boolean match = all;

                    if (!match) {
                        Dictionary dictionary = new Hashtable();
                        for (Object key : Collections.list(descriptions.keys())) {
                            dictionary.put(key, descriptions.get(key));
                        }
                        dictionary.put(UPnPService.ID, service.getId());
                        dictionary.put(UPnPService.TYPE, service.getType());
                        match = filter.match(dictionary);
                        if (match) {
                            logger.trace("Matched UPnPEvent listener for device {} service: {}.",
                                    device.getDevice().getIdentity().getUdn().toString(), service.getId());
                        }
                    }

                    if (match) {
                        logger.trace("Creating subscription callback for device {} service: {}.",
                                device.getDevice().getIdentity().getUdn().toString(), service.getId());
                        UPnPEventListenerSubscriptionCallback callback = new UPnPEventListenerSubscriptionCallback(
                                device, service, listener);
                        upnpService.getControlPoint().execute(callback);
                        callbacks.add(callback);
                    }
                }
            }

            listenerCallbacks.put(reference, callbacks);
        }

        return listener;
    }

    /**
     * Subscribes again to the services whose subscription could not be established or was lost in the meantime.
     * <p>
     * A callback stays in that state until it is really executed, and so does the callback of a removed listener
     * until its subscription is ended: the executor might not accept or not execute them. They are submitted again
     * when the device announces itself the next time.
     * </p>
     */
    void resubscribe() {
        long now = System.nanoTime();
        if (now - lastResubscribe < RESUBSCRIBE_INTERVAL_NANOS) {
            return;
        }

        for (List<UPnPEventListenerSubscriptionCallback> callbacks : new ArrayList<>(listenerCallbacks.values())) {
            for (UPnPEventListenerSubscriptionCallback callback : callbacks) {
                if (callback.isSubscriptionLost()) {
                    logger.trace("Subscribing again for device {} service: {}.",
                            device.getDevice().getIdentity().getUdn().toString(), callback.getService().getServiceId());
                    try {
                        upnpService.getControlPoint().execute(callback);
                        lastResubscribe = now;
                    } catch (RejectedExecutionException e) {
                        logger.debug("Unable to schedule subscribing again for device {} service: {}.",
                                device.getDevice().getIdentity().getUdn().toString(),
                                callback.getService().getServiceId(), e);
                    }
                }
            }
        }

        // The cleanups that are still waiting for their execution are not submitted with every announcement either
        if (retire()) {
            lastResubscribe = now;
        }
    }

    /**
     * Ends the subscriptions of the removed listeners.
     *
     * @return <code>true</code> if this has to be called again later for some of them.
     */
    private boolean retire() {
        if (retiredCallbacks.isEmpty()) {
            return false;
        }
        boolean pending = false;
        Executor executor = upnpService.getConfiguration().getSyncProtocolExecutorService();
        for (UPnPEventListenerSubscriptionCallback callback : retiredCallbacks) {
            if (callback.retire(executor)) {
                pending = true;
            } else {
                retiredCallbacks.remove(callback);
            }
        }
        return pending;
    }

    @Override
    public void removedService(ServiceReference reference, Object service) {
        logger.trace("ENTRY {}.{}: {} {}", this.getClass().getName(), "removedService", reference, service);

        List<UPnPEventListenerSubscriptionCallback> callbacks = listenerCallbacks.remove(reference);
        if (callbacks != null) {
            retiredCallbacks.addAll(callbacks);
            retire();
        }

        super.removedService(reference, service);
    }
}
