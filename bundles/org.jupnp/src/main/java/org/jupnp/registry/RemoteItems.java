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
package org.jupnp.registry;

import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jupnp.model.Constants;
import org.jupnp.model.ExpirationDetails;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.RemoteGENASubscription;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.resource.Resource;
import org.jupnp.model.types.UDN;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Internal class, required by {@link RegistryImpl}.
 *
 * @author Christian Bauer
 */
class RemoteItems extends RegistryItems<RemoteDevice, RemoteGENASubscription> {

    private final Logger logger = LoggerFactory.getLogger(Registry.class);

    RemoteItems(RegistryImpl registry) {
        super(registry);
    }

    /**
     * Adds the given remote device to the registry, or udpates its expiration timestamp.
     * <p>
     * This method first checks if there is a remote device with the same UDN already registered. If so, it
     * updates the expiration timestamp of the remote device without notifying any registry listeners. If the
     * device is truly new, all its resources are tested for conflicts with existing resources in the registry's
     * namespace, then it is added to the registry and listeners are notified that a new fully described remote
     * device is now available.
     * </p>
     * <p>
     * A device with incomplete service metadata is replaced when another retrieval makes progress. A retry that
     * added no services only updates retry progress and the registered device's expiration.
     * </p>
     *
     * @param device The remote device to be added
     */
    @Override
    void add(final RemoteDevice device) {
        add(device, 0);
    }

    /**
     * Adds the given remote device like {@link #add(RemoteDevice)}, its descriptors have the given size.
     */
    void add(final RemoteDevice device, long descriptorSize) {

        RemoteDevice registeredDevice = get(device.getIdentity().getUdn(), true);
        final RemoteDevice replacedDevice;
        RemoteDevice.DescriptorRetry oldRetry = registeredDevice == null ? null : registeredDevice.getDescriptorRetry();
        RemoteDevice.DescriptorRetry newRetry = device.getDescriptorRetry();
        if (oldRetry != null && sameDescriptorLocation(registeredDevice, device)) {
            if (newRetry == null || newRetry.describedServices > oldRetry.describedServices) {
                replacedDevice = registeredDevice;
            } else {
                registeredDevice.setDescriptorRetry(new RemoteDevice.DescriptorRetry(newRetry.nextAttemptNanos,
                        newRetry.nextServiceIndex, oldRetry.describedServices));
                replacedDevice = null;
            }
        } else {
            replacedDevice = null;
        }

        if (replacedDevice == null && update(device.getIdentity())) {
            logger.trace("Ignoring addition, device already registered: {}", device);
            return;
        }

        // A root device outranks the device graphs from other descriptor hosts which merely embed a device with its
        // UDN (see update()). These graphs are replaced, but only after the root device has been validated.
        List<RemoteDevice> replacedDevices = new ArrayList<>();
        Set<URI> replacedResources = new HashSet<>();
        for (RemoteDevice embeddedDevice : getEmbedded(device.getIdentity().getUdn())) {
            RemoteDevice embeddingRoot = embeddedDevice.getRoot();
            if (isDifferentDescriptorHost(device.getIdentity(), embeddingRoot.getIdentity())) {
                replacedDevices.add(embeddingRoot);
                for (Resource replacedResource : getResources(embeddingRoot)) {
                    replacedResources.add(replacedResource.getPathQuery());
                }
            }
        }

        // The device takes the place of the registered device with the same UDN, and of its resources
        Resource[] previousResources = replacedDevice != null ? getResources(replacedDevice) : new Resource[0];
        for (Resource previousResource : previousResources) {
            replacedResources.add(previousResource.getPathQuery());
        }

        Resource[] resources = getResources(device);

        Set<String> udns = null;
        for (Resource deviceResource : resources) {
            logger.trace("Validating remote device resource; {}", deviceResource);
            Resource registeredResource = registry.getResource(deviceResource.getPathQuery());
            if (registeredResource == null || replacedResources.contains(registeredResource.getPathQuery())) {
                continue;
            }
            // A graph from another descriptor host whose resource conflicts is replaced as well if it claims the UDN
            // of any device of this graph, as its root or as an embedded device. Otherwise, by claiming the UDN of
            // an embedded device, it would keep this graph out of the registry for as long as it is registered.
            if (udns == null) {
                udns = new HashSet<>();
                addUdns(device, udns);
            }
            RemoteDevice claimingRoot = getRegisteredRoot(registeredResource);
            if (claimingRoot != null && isDifferentDescriptorHost(device.getIdentity(), claimingRoot.getIdentity())
                    && claimsAnyUdn(claimingRoot, udns)) {
                replacedDevices.add(claimingRoot);
                for (Resource replacedResource : getResources(claimingRoot)) {
                    replacedResources.add(replacedResource.getPathQuery());
                }
            }
            if (!replacedResources.contains(registeredResource.getPathQuery())) {
                throw new RegistrationException(
                        "URI namespace conflict with already registered resource: " + deviceResource);
            }
        }

        // Anybody on the network can announce devices, don't keep any number of them. The device takes the place of
        // the registered device with the same UDN and of the device graphs it replaces, which can be claims of other
        // descriptor hosts that must not keep it out of a full registry.
        if (registry.getConfiguration() != null && getDeviceItems().size() - replacedDevices.size()
                + (replacedDevice == null ? 1 : 0) > registry.getConfiguration().getRemoteDeviceMaxCount()) {
            throw new RegistrationException("Maximum number of remote devices registered ("
                    + registry.getConfiguration().getRemoteDeviceMaxCount() + "), not adding: " + device);
        }
        checkDescriptorSize(device, descriptorSize, replacedDevices);

        for (RemoteDevice replacedGraph : replacedDevices) {
            logger.debug("Removing remote device {} of another descriptor host which claims a UDN of device {}",
                    replacedGraph, device);
            remove(replacedGraph);
        }

        if (replacedDevice != null) {
            logger.trace("Replacing remote device with newly described services: {}", replacedDevice);
            for (Resource resource : previousResources) {
                registry.removeResource(resource);
            }
            // A metadata upgrade is not a device departure. A subscription stays valid if the new graph still
            // has its service with the same event subscription URL: renewals go to that URL and events arrive at
            // a callback path made of the device UDN and the service ID. Any other subscription would be renewed
            // at an endpoint the device no longer describes, it ends as if the device had been removed.
            Iterator<RegistryItem<String, RemoteGENASubscription>> it = getSubscriptionItems().iterator();
            while (it.hasNext()) {
                final RemoteGENASubscription subscription = it.next().getItem();
                RemoteService service = subscription.getService();
                if (service.getDevice().getRoot().getIdentity().getUdn().equals(replacedDevice.getIdentity().getUdn())
                        && !registry.hasUnchangedSubscriptionEndpoint(device, service)) {
                    logger.trace("Removing outgoing subscription of replaced service: {}", subscription);
                    it.remove();
                    registry.getConfiguration().getRemoteListenerExecutor()
                            .execute(() -> subscription.end(CancelReason.DEVICE_WAS_REMOVED, null));
                }
            }
            device.continueRegistrationOf(replacedDevice);
        }

        for (Resource validatedResource : resources) {
            registry.addResource(validatedResource);
            logger.trace("Added remote device resource: {}", validatedResource);
        }

        RegistryItem item = new RegistryItem(device.getIdentity().getUdn(), device,
                getMaxAgeSeconds(device.getIdentity()));
        logger.trace("Adding hydrated remote device to registry with {} seconds expiration: {}",
                item.getExpirationDetails().getMaxAgeSeconds(), device);
        addDeviceItem(item);
        setDescriptorSize(device.getIdentity().getUdn(), descriptorSize);

        if (logger.isTraceEnabled()) {
            StringBuilder sb = new StringBuilder();
            sb.append("\n");
            sb.append("-------------------------- START Registry Namespace -----------------------------------\n");
            for (Resource resource : registry.getResources()) {
                sb.append(resource).append("\n");
            }
            sb.append("-------------------------- END Registry Namespace -----------------------------------");
            logger.trace(sb.toString());
        }

        // Only notify the listeners when the device is fully usable
        logger.trace("Completely hydrated remote device graph available, calling listeners: {}", device);
        for (final RegistryListener listener : registry.getListeners()) {
            registry.remoteListenerNotifications.added(registry.getConfiguration().getRemoteListenerExecutor(),
                    listener, device, replacedDevice);
        }
    }

    private static boolean sameDescriptorLocation(RemoteDevice first, RemoteDevice second) {
        URL location = first.getIdentity().getDescriptorURL();
        URL other = second.getIdentity().getDescriptorURL();
        return location != null && other != null && location.toExternalForm().equals(other.toExternalForm());
    }

    boolean update(RemoteDeviceIdentity rdIdentity) {

        for (LocalDevice localDevice : registry.getLocalDevices()) {
            if (localDevice.findDevice(rdIdentity.getUdn()) != null) {
                logger.trace("Ignoring update, a local device graph contains UDN");
                return true;
            }
        }

        RemoteDevice registeredRemoteDevice = get(rdIdentity.getUdn(), true);

        if (registeredRemoteDevice != null) {
            // check for IP address change
            if (isDifferentDescriptorHost(rdIdentity, registeredRemoteDevice.getIdentity())) {
                logger.trace("IP address has changed - removing the registered device graph");
                remove(registeredRemoteDevice);
                return false;
            }
        } else {
            // The UDN is at most known as an embedded device, and several device graphs can embed it. Only a graph
            // from the same descriptor host is refreshed. A graph from another descriptor host is neither refreshed
            // nor removed here, and it does not make the device known: its claim to the UDN must not keep a root
            // device with that UDN from being discovered, see add().
            for (RemoteDevice embeddedDevice : getEmbedded(rdIdentity.getUdn())) {
                if (!isDifferentDescriptorHost(rdIdentity, embeddedDevice.getRoot().getIdentity())) {
                    registeredRemoteDevice = embeddedDevice;
                    break;
                }
            }
        }

        if (registeredRemoteDevice != null) {

            if (!registeredRemoteDevice.isRoot()) {
                logger.trace("Updating root device of embedded: {}", registeredRemoteDevice);
                registeredRemoteDevice = registeredRemoteDevice.getRoot();
            }

            final RegistryItem<UDN, RemoteDevice> item = new RegistryItem<>(
                    registeredRemoteDevice.getIdentity().getUdn(), registeredRemoteDevice,
                    getMaxAgeSeconds(rdIdentity));

            logger.trace("Updating expiration of: {}", registeredRemoteDevice);
            addDeviceItem(item);

            logger.trace("Remote device updated, calling listeners: {}", registeredRemoteDevice);
            for (final RegistryListener listener : registry.getListeners()) {
                registry.remoteListenerNotifications.updated(registry.getConfiguration().getRemoteListenerExecutor(),
                        listener, item.getItem());
            }

            return true;

        }
        return false;
    }

    private static boolean isDifferentDescriptorHost(RemoteDeviceIdentity identity, RemoteDeviceIdentity other) {
        if (identity == null || other == null) {
            return false;
        }
        URL descriptorUrl = identity.getDescriptorURL();
        URL otherDescriptorUrl = other.getDescriptorURL();
        return descriptorUrl != null && otherDescriptorUrl != null
                && !descriptorUrl.getHost().equalsIgnoreCase(otherDescriptorUrl.getHost());
    }

    /**
     * @return The registered root device of the device graph that the given resource belongs to, <code>null</code>
     *         if it does not belong to a registered remote device graph.
     */
    private RemoteDevice getRegisteredRoot(Resource resource) {
        if (!(resource.getModel() instanceof RemoteService)) {
            return null;
        }
        RemoteDevice device = ((RemoteService) resource.getModel()).getDevice();
        if (device == null) {
            return null;
        }
        RemoteDevice root = device.getRoot();
        return get(root.getIdentity().getUdn(), true) == root ? root : null;
    }

    private static void addUdns(RemoteDevice device, Set<String> udns) {
        udns.add(device.getIdentity().getUdn().getIdentifierString());
        for (RemoteDevice embeddedDevice : device.getEmbeddedDevices()) {
            if (embeddedDevice != null) {
                addUdns(embeddedDevice, udns);
            }
        }
    }

    private static boolean claimsAnyUdn(RemoteDevice device, Set<String> udns) {
        if (udns.contains(device.getIdentity().getUdn().getIdentifierString())) {
            return true;
        }
        for (RemoteDevice embeddedDevice : device.getEmbeddedDevices()) {
            if (embeddedDevice != null && claimsAnyUdn(embeddedDevice, udns)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return The seconds after which the device with the given identity expires, unless it is refreshed.
     */
    protected int getMaxAgeSeconds(RemoteDeviceIdentity rdIdentity) {
        // Override the device's maximum age if configured (systems without multicast support)
        Integer maxAgeSeconds = null;
        if (registry.getConfiguration() != null) {
            maxAgeSeconds = registry.getConfiguration().getRemoteDeviceMaxAgeSeconds();
        }
        if (maxAgeSeconds == null) {
            // The device's own proposal is whatever its advertisement said, it must not keep the device
            // registered for an unlimited (or practically unlimited) time after its last advertisement
            maxAgeSeconds = rdIdentity.getMaxAgeSeconds();
            if (maxAgeSeconds == ExpirationDetails.UNLIMITED_AGE
                    || maxAgeSeconds > Constants.MAX_ADVERTISEMENT_AGE_SECONDS) {
                maxAgeSeconds = Constants.MAX_ADVERTISEMENT_AGE_SECONDS;
            }
        }
        return maxAgeSeconds;
    }

    /**
     * Removes the given device from the registry and notifies registry listeners.
     *
     * @param remoteDevice The device to remove from the registry.
     * @return <tt>true</tt> if the given device was found and removed from the registry, false if it wasn't registered.
     */
    @Override
    boolean remove(final RemoteDevice remoteDevice) {
        return remove(remoteDevice, false);
    }

    boolean remove(final RemoteDevice remoteDevice, boolean shuttingDown) throws RegistrationException {
        final RemoteDevice registeredDevice = get(remoteDevice.getIdentity().getUdn(), true);
        if (registeredDevice != null) {

            logger.trace("Removing remote device from registry: {}", remoteDevice);

            // Resources
            for (Resource deviceResource : getResources(registeredDevice)) {
                if (registry.removeResource(deviceResource)) {
                    logger.trace("Unregistered resource: {}", deviceResource);
                }
            }

            // Active subscriptions
            Iterator<RegistryItem<String, RemoteGENASubscription>> it = getSubscriptionItems().iterator();
            while (it.hasNext()) {
                final RegistryItem<String, RemoteGENASubscription> outgoingSubscription = it.next();

                // The service might belong to an embedded device, the registered device is always its root
                UDN subscriptionForUDN = outgoingSubscription.getItem().getService().getDevice().getRoot().getIdentity()
                        .getUdn();

                if (subscriptionForUDN.equals(registeredDevice.getIdentity().getUdn())) {
                    logger.trace("Removing outgoing subscription: {}", outgoingSubscription.getKey());
                    it.remove();
                    if (!shuttingDown) {
                        registry.getConfiguration().getRemoteListenerExecutor().execute(
                                () -> outgoingSubscription.getItem().end(CancelReason.DEVICE_WAS_REMOVED, null));
                    }
                }
            }

            removeDeviceItem(registeredDevice.getIdentity().getUdn());
            setDescriptorSize(registeredDevice.getIdentity().getUdn(), 0);

            // Only notify listeners if we are NOT in the process of shutting down the registry
            if (!shuttingDown) {
                for (final RegistryListener listener : registry.getListeners()) {
                    registry.remoteListenerNotifications.removed(
                            registry.getConfiguration().getRemoteListenerExecutor(), listener, registeredDevice);
                }
            }

            return true;
        }

        return false;
    }

    @Override
    void removeAll() {
        removeAll(false);
    }

    void removeAll(boolean shuttingDown) {
        RemoteDevice[] allDevices = get().toArray(new RemoteDevice[get().size()]);
        for (RemoteDevice device : allDevices) {
            remove(device, shuttingDown);
        }
    }

    /* ############################################################################################################ */

    void start() {
        // Noop
    }

    @Override
    void maintain() {

        if (getDeviceItems().isEmpty()) {
            return;
        }

        // Remove expired remote devices
        Map<UDN, RemoteDevice> expiredRemoteDevices = new HashMap<>();
        for (RegistryItem<UDN, RemoteDevice> remoteItem : getDeviceItems()) {
            logger.trace("Device '{}' expires in seconds: {}", remoteItem.getItem(),
                    remoteItem.getExpirationDetails().getSecondsUntilExpiration());
            if (remoteItem.getExpirationDetails().hasExpired(false)) {
                expiredRemoteDevices.put(remoteItem.getKey(), remoteItem.getItem());
            }
        }
        for (RemoteDevice remoteDevice : expiredRemoteDevices.values()) {
            logger.trace("Removing expired: {}", remoteDevice);
            remove(remoteDevice);
        }

        // Renew outgoing subscriptions
        Set<RemoteGENASubscription> expiredOutgoingSubscriptions = new HashSet<>();
        List<RegistryItem<String, RemoteGENASubscription>> lostOutgoingSubscriptions = new ArrayList<>();
        for (RegistryItem<String, RemoteGENASubscription> item : getSubscriptionItems()) {
            ExpirationDetails expirationDetails = item.getExpirationDetails();
            if (expirationDetails.getRenewAttempts() < 1) {
                if (expirationDetails.hasExpired(true)) {
                    if (expirationDetails.hasExpired(false)) {
                        // Already overdue (e.g. the registry was paused), the renewal still gets the full duration
                        // to complete before the subscription is given up below
                        expirationDetails.stampLastRefresh();
                    }
                    expiredOutgoingSubscriptions.add(item.getItem());
                    expirationDetails.renewAttempted();
                }
            } else if (expirationDetails.hasExpired(false)) {
                // The renewal is only queued here and either replaces or removes the item when it is executed. It
                // did neither (e.g. the executor discarded it) and the remote service has dropped the subscription.
                // Ending it is queued as well, so it is repeated after another duration if that was not executed
                lostOutgoingSubscriptions.add(item);
                expirationDetails.stampLastRefresh();
            }
        }
        for (RemoteGENASubscription subscription : expiredOutgoingSubscriptions) {
            logger.trace("Renewing outgoing subscription: {}", subscription);
            renewOutgoingSubscription(subscription);
        }
        for (RegistryItem<String, RemoteGENASubscription> item : lostOutgoingSubscriptions) {
            logger.trace("Ending outgoing subscription, not renewed before it expired: {}", item.getItem());
            endLostOutgoingSubscription(item);
        }
    }

    public void resume() {
        logger.trace("Updating remote device expiration timestamps on resume");
        List<RemoteDeviceIdentity> toUpdate = new ArrayList<>();
        for (RegistryItem<UDN, RemoteDevice> remoteItem : getDeviceItems()) {
            toUpdate.add(remoteItem.getItem().getIdentity());
        }
        for (RemoteDeviceIdentity identity : toUpdate) {
            update(identity);
        }
    }

    @Override
    void shutdown() {
        // RegistryImpl#shutdown() has sent the unsubscribe requests before it took the lock, as they block on the
        // network. It also ends the subscriptions that are still registered here, after it has released the lock.
        logger.trace("Removing the remaining outgoing subscriptions to remote devices during shutdown");
        List<RemoteGENASubscription> remoteSubscriptions = new ArrayList<>();
        for (RegistryItem<String, RemoteGENASubscription> item : getSubscriptionItems()) {
            remoteSubscriptions.add(item.getItem());
        }
        for (RemoteGENASubscription remoteSubscription : remoteSubscriptions) {
            removeSubscription(remoteSubscription);
        }

        logger.trace("Removing all remote devices from registry during shutdown");
        removeAll(true);
    }

    /* ############################################################################################################ */

    protected void renewOutgoingSubscription(final RemoteGENASubscription subscription) {
        registry.executeAsyncProtocol(registry.getProtocolFactory().createSendingRenewal(subscription));
    }

    private void endLostOutgoingSubscription(RegistryItem<String, RemoteGENASubscription> expected) {
        // If the executor discards this task, maintenance will schedule it again. A successful renewal replaces
        // the registry item, so this task must remove only the exact expired item it was scheduled for.
        registry.getConfiguration().getRemoteListenerExecutor().execute(() -> {
            if (registry.removeRemoteSubscriptionIfCurrent(expected)) {
                expected.getItem().end(CancelReason.RENEWAL_FAILED, null);
            }
        });
    }

    boolean removeSubscriptionIfCurrent(RegistryItem<String, RemoteGENASubscription> expected) {
        Iterator<RegistryItem<String, RemoteGENASubscription>> items = getSubscriptionItems().iterator();
        while (items.hasNext()) {
            if (items.next() == expected) {
                items.remove();
                return true;
            }
        }
        return false;
    }

    /* ############################################################################################################ */

    // The size of the descriptors of each registered remote root device, and of all of them
    private final Map<UDN, Long> descriptorSizes = new HashMap<>();
    private long descriptorSizeTotal;

    /**
     * Refuses a device whose descriptors don't fit into
     * {@link org.jupnp.UpnpServiceConfiguration#getRemoteDescriptorsMaxSize()} together with those of the registered
     * devices. The size of a registered device with the same UDN is replaced, not counted twice, and those of the
     * device graphs which the device replaces don't count. A device added without a size is not limited.
     */
    private void checkDescriptorSize(RemoteDevice device, long descriptorSize, List<RemoteDevice> replacedDevices)
            throws RegistrationException {
        if (descriptorSize <= 0 || registry.getConfiguration() == null) {
            return;
        }
        long replacedSize = descriptorSizes.getOrDefault(device.getIdentity().getUdn(), 0L);
        for (RemoteDevice replacedDevice : replacedDevices) {
            replacedSize += descriptorSizes.getOrDefault(replacedDevice.getIdentity().getUdn(), 0L);
        }
        long maxSize = registry.getConfiguration().getRemoteDescriptorsMaxSize();
        if (descriptorSizeTotal - replacedSize + descriptorSize > maxSize) {
            throw new RegistrationException(
                    "Maximum size of remote device descriptors registered (" + maxSize + "), not adding: " + device);
        }
    }

    /**
     * Sets the size of the descriptors of the registered root device with the given UDN, 0 when it is removed.
     */
    private void setDescriptorSize(UDN udn, long descriptorSize) {
        Long previous = descriptorSize > 0 ? descriptorSizes.put(udn, descriptorSize) : descriptorSizes.remove(udn);
        descriptorSizeTotal += descriptorSize - (previous == null ? 0 : previous);
    }
}
