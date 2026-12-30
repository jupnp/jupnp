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

import java.util.Dictionary;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.jupnp.controlpoint.SubscriptionCallback;
import org.jupnp.model.ModelUtil;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.GENASubscription;
import org.jupnp.model.gena.RemoteGENASubscription;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.state.StateVariableValue;
import org.jupnp.osgi.impl.UPnPDeviceImpl;
import org.jupnp.osgi.impl.UPnPServiceImpl;
import org.jupnp.osgi.util.ConcurrentHashMapDictionary;
import org.jupnp.osgi.util.OSGiDataConverter;
import org.osgi.service.upnp.UPnPDevice;
import org.osgi.service.upnp.UPnPEventListener;

/**
 * Adapter between jUPnP GENA subscription and OSGi UPnPEventListener.
 *
 * @author Bruce Green
 */
public class UPnPEventListenerSubscriptionCallback extends SubscriptionCallback {

    private UPnPDeviceImpl device;
    private UPnPServiceImpl service;
    private final AtomicReference<UPnPEventListener> listener;
    private final AtomicBoolean cancellationRequested = new AtomicBoolean();
    // Set while there is no subscription and no attempt to establish it has been started: initially, when it could
    // not be established and when it was lost although the device is still there
    private final AtomicBoolean subscriptionLost = new AtomicBoolean(true);
    // Set while the cleanup for the removed listener has not been run
    private final AtomicBoolean retirementPending = new AtomicBoolean();
    // Whether the previous attempt to subscribe has failed as well, only used with this callback locked
    private boolean failedBefore;

    protected UPnPEventListenerSubscriptionCallback(UPnPDeviceImpl device, UPnPServiceImpl service,
            UPnPEventListener listener) {
        super(service.getService());

        this.device = device;
        this.service = service;
        this.listener = new AtomicReference<>(listener);
    }

    /**
     * Ends the subscription in the background, its listener has been removed.
     *
     * @return <code>true</code> as long as the cleanup has not been run, the caller is then expected to call this
     *         method again later: an executor does not necessarily execute what has been submitted to it.
     */
    boolean retire(Executor executor) {
        if (listener.getAndSet(null) != null) {
            retirementPending.set(true);
        }
        if (retirementPending.get()) {
            try {
                executor.execute(this::endIfEstablished);
            } catch (RejectedExecutionException e) {
                logger.debug("Unable to schedule subscription cleanup for a removed listener", e);
            }
        }
        return retirementPending.get();
    }

    private void endIfEstablished() {
        retirementPending.set(false);
        GENASubscription activeSubscription = getSubscription();
        if (activeSubscription != null && cancellationRequested.compareAndSet(false, true)) {
            if (activeSubscription instanceof RemoteGENASubscription) {
                // Without a listener the subscription must not be renewed anymore, even if the unsubscribe request
                // is never executed
                getControlPoint().getRegistry().removeRemoteSubscription((RemoteGENASubscription) activeSubscription);
            }
            try {
                end();
            } catch (RejectedExecutionException e) {
                logger.debug("Unable to schedule unsubscribing for a removed listener", e);
            }
        }
    }

    @Override
    public void run() {
        // A callback already queued for retry can outlive the tracked OSGi service. It can also have been queued
        // more than once, as the subscription is lost until an attempt to establish it is really started.
        if (takeSubscriptionLost()) {
            super.run();
        }
    }

    /**
     * @return <code>true</code> if the subscription has not been established yet, could not be established or has
     *         ended although the device is still there, and no attempt to establish it has been started since. The
     *         caller is then expected to execute this callback (again).
     */
    boolean isSubscriptionLost() {
        return listener.get() != null && subscriptionLost.get();
    }

    /**
     * @return <code>true</code>, once, if the subscription {@link #isSubscriptionLost() is lost}, an attempt to
     *         establish it has to follow.
     */
    boolean takeSubscriptionLost() {
        return listener.get() != null && subscriptionLost.getAndSet(false);
    }

    private String getDeviceId() {
        return (String) device.getDescriptions(null).get(UPnPDevice.UDN);
    }

    private String getServiceId() {
        return service.getId();
    }

    @Override
    protected void failed(GENASubscription subscription, UpnpResponse responseStatus, Exception exception,
            String defaultMsg) {
        if (listener.get() == null) {
            return;
        }
        subscriptionLost.set(true);
        if (failedBefore) {
            // Another attempt is made when the device announces itself, don't report each of them as an error
            logger.debug("Failed again to establish subscription for device {} service {}: {}", getDeviceId(),
                    getServiceId(), defaultMsg);
            return;
        }
        failedBefore = true;

        logger.error("Failed to establish subscription for device {} service {}.", ModelUtil.toLogString(getDeviceId()),
                ModelUtil.toLogString(getServiceId()));

        if (responseStatus != null) {
            logger.error("Response status code: {}", responseStatus.getStatusCode());
            logger.error("Response status message: {}", ModelUtil.toLogString(responseStatus.getStatusMessage()));
            logger.error("Response details: {}", ModelUtil.toLogString(responseStatus.getResponseDetails()));
        }
        if (exception != null) {
            logger.error("Exception: {}", ModelUtil.toLogString(exception.getMessage()));
        }
        logger.error("Default message: {}", ModelUtil.toLogString(defaultMsg));
    }

    @Override
    protected void established(GENASubscription subscription) {
        if (listener.get() == null) {
            // Retirement can also race with a subscription that is already in flight.
            endIfEstablished();
            return;
        }
        failedBefore = false;
        logger.trace("Established subscription {} for device {} service {}.", subscription.getSubscriptionId(),
                getDeviceId(), getServiceId());
    }

    @Override
    protected void ended(GENASubscription subscription, CancelReason reason, UpnpResponse responseStatus) {
        if (reason == null) {
            logger.trace("Subscription {} for device {} service {} ended.", subscription.getSubscriptionId(),
                    getDeviceId(), getServiceId());
        } else {
            logger.error("Subscription {} for device {} service {} ended with reason {}.",
                    ModelUtil.toLogString(subscription.getSubscriptionId()), ModelUtil.toLogString(getDeviceId()),
                    ModelUtil.toLogString(getServiceId()), reason);
            if (reason == CancelReason.RENEWAL_FAILED) {
                // Neither is the device gone nor did anybody unsubscribe, a renewal request has failed
                subscriptionLost.set(true);
            }
        }
    }

    @Override
    protected void eventReceived(GENASubscription subscription) {
        UPnPEventListener target = listener.get();
        if (target == null) {
            return;
        }
        logger.trace("Subscription {} for device {} service {} received event.", subscription.getSubscriptionId(),
                getDeviceId(), getServiceId());
        Map<String, StateVariableValue> values = subscription.getCurrentValues();
        // the names are chosen by the remote device: not a Hashtable, see ConcurrentHashMapDictionary
        Dictionary<String, Object> dictionary = new ConcurrentHashMapDictionary<>();

        for (String key : values.keySet()) {
            StateVariableValue variable = values.get(key);

            Object value = OSGiDataConverter.toOSGiValue(variable.getDatatype(), variable.getValue());

            if (value == null) {
                logger.error("Cannot convert variable {} to OSGi type {}.",
                        ModelUtil.toLogString(variable.getStateVariable().getName()),
                        ModelUtil.toLogString(variable.getDatatype().getDisplayString()));
                // A Dictionary cannot hold null values: leave this variable out, the others are still delivered
                continue;
            }

            dictionary.put(variable.getStateVariable().getName(), value);
        }

        if (!dictionary.isEmpty() && listener.get() == target) {
            target.notifyUPnPEvent(getDeviceId(), getServiceId(), dictionary);
        }
    }

    @Override
    protected void eventsMissed(GENASubscription subscription, int numberOfMissedEvents) {
        logger.warn("Subscription {} for device {} service {} missed {} events.",
                ModelUtil.toLogString(subscription.getSubscriptionId()), ModelUtil.toLogString(getDeviceId()),
                ModelUtil.toLogString(getServiceId()), numberOfMissedEvents);
    }

    @Override
    protected void invalidMessage(RemoteGENASubscription subscription, UnsupportedDataException e) {
        logger.trace("Subscription {} for device {} service {} received invalid XML message causing exception {}.",
                subscription.getSubscriptionId(), getDeviceId(), getServiceId(), e.toString());
    }
}
