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
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import org.jupnp.UpnpService;
import org.jupnp.UpnpServiceConfiguration;
import org.jupnp.model.DiscoveryOptions;
import org.jupnp.model.ExpirationDetails;
import org.jupnp.model.ModelUtil;
import org.jupnp.model.ServiceReference;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.LocalGENASubscription;
import org.jupnp.model.gena.RemoteGENASubscription;
import org.jupnp.model.meta.Device;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.meta.Service;
import org.jupnp.model.resource.DeviceDescriptorResource;
import org.jupnp.model.resource.IconResource;
import org.jupnp.model.resource.Resource;
import org.jupnp.model.resource.ServiceControlResource;
import org.jupnp.model.resource.ServiceDescriptorResource;
import org.jupnp.model.resource.ServiceEventCallbackResource;
import org.jupnp.model.resource.ServiceEventSubscriptionResource;
import org.jupnp.model.types.DeviceType;
import org.jupnp.model.types.ServiceType;
import org.jupnp.model.types.UDN;
import org.jupnp.protocol.ProtocolFactory;
import org.jupnp.transport.Router;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Default implementation of {@link Registry}.
 *
 * @author Christian Bauer
 */
public class RegistryImpl implements Registry {

    // Devices on the network decide how many outgoing subscriptions there are and how long it takes to cancel them
    private static final int MAX_UNSUBSCRIBE_THREADS = 16;

    private static final long PENDING_EVENT_WAIT_NANOS = TimeUnit.SECONDS.toNanos(1);
    // A stray event with an unknown subscription identifier must not use up the wait of the genuine initial event
    private static final int PENDING_EVENT_WAITERS_PER_SUBSCRIPTION = 2;

    private final Logger logger = LoggerFactory.getLogger(Registry.class);

    protected UpnpService upnpService;
    protected RegistryMaintainer registryMaintainer;
    protected final Set<RemoteGENASubscription> pendingSubscriptionsLock = new HashSet<>();
    // Both maps are guarded by pendingSubscriptionsLock. A null waiter key denotes the legacy unscoped lookup.
    // Like the event callback path, the keys identify a service by its device UDN and service ID, also for a
    // subscription which refers to another instance of the service than the callback resource.
    private final Map<ServiceReference, Integer> pendingSubscriptionsByService = new HashMap<>();
    private final Map<ServiceReference, Integer> pendingSubscriptionWaiters = new HashMap<>();
    protected Object lock = new Object();

    public RegistryImpl() {
    }

    /**
     * Starts background maintenance immediately.
     */
    public RegistryImpl(UpnpService upnpService) {
        logger.trace("Creating Registry: {}", getClass().getName());

        this.upnpService = upnpService;

        logger.trace("Starting registry background maintenance...");
        synchronized (lock) {
            registryMaintainer = createRegistryMaintainer();
            if (registryMaintainer != null) {
                getConfiguration().getRegistryMaintainerExecutor().execute(registryMaintainer);
            }
        }
    }

    @Override
    public UpnpService getUpnpService() {
        return upnpService;
    }

    @Override
    public UpnpServiceConfiguration getConfiguration() {
        return getUpnpService().getConfiguration();
    }

    @Override
    public ProtocolFactory getProtocolFactory() {
        return getUpnpService().getProtocolFactory();
    }

    protected RegistryMaintainer createRegistryMaintainer() {
        return new RegistryMaintainer(this, getConfiguration().getRegistryMaintenanceIntervalMillis());
    }

    // #################################################################################################

    protected final Set<RegistryListener> registryListeners = new CopyOnWriteArraySet<>();

    // Whether resources of this class might match other paths than their own. jUPnP's own resource classes do not
    // override Resource#matches(URI), the registry finds them by their path. Any other class, a subclass of one of
    // these included, can override it, so the registry asks each of its resources. Compares the classes, and does not
    // look up the method by name: R8 can rename or remove it when it shrinks an Android app.
    private static boolean hasCustomResourceMatch(Class<?> type) {
        return type != Resource.class && type != DeviceDescriptorResource.class && type != IconResource.class
                && type != ServiceControlResource.class && type != ServiceDescriptorResource.class
                && type != ServiceEventCallbackResource.class && type != ServiceEventSubscriptionResource.class;
    }

    protected final Map<URI, RegistryItem<URI, Resource>> resourceItems = new ConcurrentHashMap<>();
    private final Set<URI> customResourcePaths = ConcurrentHashMap.newKeySet();
    protected final List<Runnable> pendingExecutions = new LinkedList<>();

    // in the methods that acquire both locks at the same time always acquire remoteItemsLock first
    protected final ReentrantReadWriteLock remoteItemsLock = new ReentrantReadWriteLock(true);
    protected final ReentrantReadWriteLock localItemsLock = new ReentrantReadWriteLock(true);
    protected final RemoteItems remoteItems = new RemoteItems(this);
    protected final LocalItems localItems = new LocalItems(this);
    // One for each of the executors, so a notification is always delivered by a thread of the executor it is meant for
    final ListenerNotifications<RemoteDevice> remoteListenerNotifications = new ListenerNotifications<>(
            this::isRegisteredListener, this::getRemoteDevices,
            (listener, device) -> listener.remoteDeviceAdded(this, device),
            (listener, device) -> listener.remoteDeviceUpdated(this, device),
            (listener, device) -> listener.remoteDeviceRemoved(this, device));
    final ListenerNotifications<LocalDevice> localListenerNotifications = new ListenerNotifications<>(
            this::isRegisteredListener, this::getLocalDevices,
            (listener, device) -> listener.localDeviceAdded(this, device), (listener, device) -> {
            }, (listener, device) -> listener.localDeviceRemoved(this, device));

    // #################################################################################################

    @Override
    public void addListener(RegistryListener listener) {
        registryListeners.add(listener);
    }

    @Override
    public void removeListener(RegistryListener listener) {
        for (RegistryListener registered : registryListeners) {
            if (registered.equals(listener) && registryListeners.remove(registered)) {
                remoteListenerNotifications.forget(registered);
                localListenerNotifications.forget(registered);
                return;
            }
        }
    }

    private boolean isRegisteredListener(RegistryListener listener) {
        // The notification state of a listener belongs to the registered instance, as in removeListener()
        for (RegistryListener registered : getListeners()) {
            if (registered == listener) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Collection<RegistryListener> getListeners() {
        return Collections.unmodifiableCollection(registryListeners);
    }

    @Override
    public boolean notifyDiscoveryStart(final RemoteDevice device) {
        // Exit if we have it already, this is atomic inside this method, finally
        if (getRemoteDevice(device.getIdentity().getUdn(), true) != null) {
            logger.trace("Not notifying listeners, already registered: {}", device);
            return false;
        }

        for (final RegistryListener listener : getListeners()) {
            getConfiguration().getRegistryListenerExecutor()
                    .execute(() -> listener.remoteDeviceDiscoveryStarted(RegistryImpl.this, device));
        }

        return true;
    }

    @Override
    public void notifyDiscoveryFailure(final RemoteDevice device, final Exception e) {
        for (final RegistryListener listener : getListeners()) {
            getConfiguration().getRegistryListenerExecutor()
                    .execute(() -> listener.remoteDeviceDiscoveryFailed(RegistryImpl.this, device, e));
        }
    }

    // #################################################################################################

    @Override
    public void addDevice(LocalDevice localDevice) {
        // Write lock, a remote device claiming the UDN of the local device is removed
        remoteItemsLock.writeLock().lock();
        try {
            localItemsLock.writeLock().lock();
            try {
                localItems.add(localDevice);
            } finally {
                localItemsLock.writeLock().unlock();
            }
        } finally {
            remoteItemsLock.writeLock().unlock();
        }
    }

    @Override
    public void addDevice(LocalDevice localDevice, DiscoveryOptions options) {
        // Write lock, a remote device claiming the UDN of the local device is removed
        remoteItemsLock.writeLock().lock();
        try {
            localItemsLock.writeLock().lock();
            try {
                localItems.add(localDevice, options);
            } finally {
                localItemsLock.writeLock().unlock();
            }
        } finally {
            remoteItemsLock.writeLock().unlock();
        }
    }

    @Override
    public void setDiscoveryOptions(UDN udn, DiscoveryOptions options) {
        localItemsLock.writeLock().lock();
        try {
            localItems.setDiscoveryOptions(udn, options);
        } finally {
            localItemsLock.writeLock().unlock();
        }
    }

    @Override
    public DiscoveryOptions getDiscoveryOptions(UDN udn) {
        localItemsLock.readLock().lock();
        try {
            return localItems.getDiscoveryOptions(udn);
        } finally {
            localItemsLock.readLock().unlock();
        }
    }

    @Override
    public void addDevice(RemoteDevice remoteDevice) {
        addDevice(remoteDevice, 0);
    }

    @Override
    public void addDevice(RemoteDevice remoteDevice, long descriptorSize) {
        remoteItemsLock.writeLock().lock();
        try {
            localItemsLock.readLock().lock();
            try {
                remoteItems.add(remoteDevice, descriptorSize);
            } finally {
                localItemsLock.readLock().unlock();
            }
        } finally {
            remoteItemsLock.writeLock().unlock();
        }
    }

    @Override
    public boolean update(RemoteDeviceIdentity rdIdentity) {
        remoteItemsLock.writeLock().lock();
        try {
            localItemsLock.readLock().lock();
            try {
                return remoteItems.update(rdIdentity);
            } finally {
                localItemsLock.readLock().unlock();
            }
        } finally {
            remoteItemsLock.writeLock().unlock();
        }
    }

    @Override
    public boolean removeDevice(LocalDevice localDevice) {
        localItemsLock.writeLock().lock();
        try {
            return localItems.remove(localDevice);
        } finally {
            localItemsLock.writeLock().unlock();
        }
    }

    @Override
    public boolean removeDevice(RemoteDevice remoteDevice) {
        remoteItemsLock.writeLock().lock();
        try {
            return remoteItems.remove(remoteDevice);
        } finally {
            remoteItemsLock.writeLock().unlock();
        }
    }

    @Override
    public void removeAllLocalDevices() {
        localItemsLock.writeLock().lock();
        try {
            localItems.removeAll();
        } finally {
            localItemsLock.writeLock().unlock();
        }
    }

    @Override
    public void removeAllRemoteDevices() {
        remoteItemsLock.writeLock().lock();
        try {
            remoteItems.removeAll();
        } finally {
            remoteItemsLock.writeLock().unlock();
        }
    }

    @Override
    public boolean removeDevice(UDN udn) {
        Device device = getDevice(udn, true);
        if (device != null && device instanceof LocalDevice) {
            return removeDevice((LocalDevice) device);
        }
        if (device != null && device instanceof RemoteDevice) {
            return removeDevice((RemoteDevice) device);
        }
        return false;
    }

    @Override
    public Device getDevice(UDN udn, boolean rootOnly) {
        Device device;

        if ((device = getLocalDevice(udn, rootOnly)) != null) {
            return device;
        }
        if ((device = getRemoteDevice(udn, rootOnly)) != null) {
            return device;
        }

        return null;
    }

    @Override
    public LocalDevice getLocalDevice(UDN udn, boolean rootOnly) {
        localItemsLock.readLock().lock();
        try {
            return localItems.get(udn, rootOnly);
        } finally {
            localItemsLock.readLock().unlock();
        }
    }

    @Override
    public RemoteDevice getRemoteDevice(UDN udn, boolean rootOnly) {
        remoteItemsLock.readLock().lock();
        try {
            return remoteItems.get(udn, rootOnly);
        } finally {
            remoteItemsLock.readLock().unlock();
        }
    }

    @Override
    public Collection<LocalDevice> getLocalDevices() {
        localItemsLock.readLock().lock();
        try {
            return Collections.unmodifiableCollection(localItems.get());
        } finally {
            localItemsLock.readLock().unlock();
        }
    }

    @Override
    public Collection<RemoteDevice> getRemoteDevices() {
        remoteItemsLock.readLock().lock();
        try {
            return Collections.unmodifiableCollection(remoteItems.get());
        } finally {
            remoteItemsLock.readLock().unlock();
        }
    }

    @Override
    public Collection<Device> getDevices() {
        Set<Device> all = new HashSet<>();

        remoteItemsLock.readLock().lock();
        try {
            all.addAll(remoteItems.get());
        } finally {
            remoteItemsLock.readLock().unlock();
        }

        localItemsLock.readLock().lock();
        try {
            all.addAll(localItems.get());
        } finally {
            localItemsLock.readLock().unlock();
        }

        return Collections.unmodifiableCollection(all);
    }

    @Override
    public Collection<Device> getDevices(DeviceType deviceType) {
        Collection<Device> devices = new HashSet<>();

        remoteItemsLock.readLock().lock();
        try {
            devices.addAll(remoteItems.get(deviceType));
        } finally {
            remoteItemsLock.readLock().unlock();
        }

        localItemsLock.readLock().lock();
        try {
            devices.addAll(localItems.get(deviceType));
        } finally {
            localItemsLock.readLock().unlock();
        }

        return Collections.unmodifiableCollection(devices);
    }

    @Override
    public Collection<Device> getDevices(ServiceType serviceType) {
        Collection<Device> devices = new HashSet<>();

        remoteItemsLock.readLock().lock();
        try {
            devices.addAll(remoteItems.get(serviceType));
        } finally {
            remoteItemsLock.readLock().unlock();
        }

        localItemsLock.readLock().lock();
        try {
            devices.addAll(localItems.get(serviceType));
        } finally {
            localItemsLock.readLock().unlock();
        }

        return Collections.unmodifiableCollection(devices);
    }

    @Override
    public Service getService(ServiceReference serviceReference) {
        Device device;
        if ((device = getDevice(serviceReference.getUdn(), false)) != null) {
            return device.findService(serviceReference.getServiceId());
        }
        return null;
    }

    // #################################################################################################

    @Override
    public Resource getResource(URI pathQuery) throws IllegalArgumentException {
        if (pathQuery.isAbsolute()) {
            throw new IllegalArgumentException("Resource URI can not be absolute, only path and query:" + pathQuery);
        }

        // Note: Looks up resourceItems by key for performance reasons, remote devices register a resource per service

        Resource resource = findMatchingResource(pathQuery);
        if (resource != null) {
            return resource;
        }

        // TODO: UPNP VIOLATION: Fuppes on my ReadyNAS thinks it's a cool idea to add a slash at the end of the callback
        // URI...
        // It also cuts off any query parameters in the callback URL - nice!
        if (pathQuery.getPath().endsWith("/")) {
            URI pathQueryWithoutSlash = URI
                    .create(pathQuery.toString().substring(0, pathQuery.toString().length() - 1));
            return findMatchingResource(pathQueryWithoutSlash);
        }
        return null;
    }

    private Resource findMatchingResource(URI pathQuery) {
        RegistryItem<URI, Resource> exact = resourceItems.get(pathQuery);
        if (exact != null && exact.getItem().matches(pathQuery)) {
            return exact.getItem();
        }

        // Only explicitly registered custom resource classes can choose to match an alias.
        for (URI path : customResourcePaths) {
            RegistryItem<URI, Resource> candidate = resourceItems.get(path);
            if (candidate != null && candidate != exact && candidate.getItem().matches(pathQuery)) {
                return candidate.getItem();
            }
        }
        return null;
    }

    @Override
    public <T extends Resource> T getResource(Class<T> resourceType, URI pathQuery) throws IllegalArgumentException {
        Resource resource = getResource(pathQuery);
        if (resource != null && resourceType.isAssignableFrom(resource.getClass())) {
            return (T) resource;
        }
        return null;
    }

    @Override
    public Collection<Resource> getResources() {
        Collection<Resource> s = new HashSet<>(resourceItems.size());

        for (RegistryItem<URI, Resource> resourceItem : resourceItems.values()) {
            s.add(resourceItem.getItem());
        }
        return s;
    }

    @Override
    public <T extends Resource> Collection<T> getResources(Class<T> resourceType) {
        Collection<T> s = new HashSet<>(resourceItems.size());
        for (RegistryItem<URI, Resource> resourceItem : resourceItems.values()) {
            if (resourceType.isAssignableFrom(resourceItem.getItem().getClass())) {
                s.add((T) resourceItem.getItem());
            }
        }
        return s;
    }

    @Override
    public void addResource(Resource resource) {
        addResource(resource, ExpirationDetails.UNLIMITED_AGE);
    }

    @Override
    public void addResource(Resource resource, int maxAgeSeconds) {
        URI path = resource.getPathQuery();
        RegistryItem<URI, Resource> item = new RegistryItem<>(path, resource, maxAgeSeconds);
        boolean customMatcher = hasCustomResourceMatch(resource.getClass());
        synchronized (resourceItems) {
            resourceItems.put(path, item);
            if (customMatcher) {
                customResourcePaths.add(path);
            } else {
                customResourcePaths.remove(path);
            }
        }
    }

    @Override
    public boolean removeResource(Resource resource) {
        synchronized (resourceItems) {
            URI path = resource.getPathQuery();
            customResourcePaths.remove(path);
            return resourceItems.remove(path) != null;
        }
    }

    // #################################################################################################

    @Override
    public void addLocalSubscription(LocalGENASubscription subscription) {
        localItemsLock.writeLock().lock();
        try {
            localItems.addSubscription(subscription);
        } finally {
            localItemsLock.writeLock().unlock();
        }
    }

    @Override
    public LocalGENASubscription getLocalSubscription(String subscriptionId) {
        localItemsLock.readLock().lock();
        try {
            return localItems.getSubscription(subscriptionId);
        } finally {
            localItemsLock.readLock().unlock();
        }
    }

    @Override
    public boolean addLocalSubscriptionIfCapacity(LocalGENASubscription subscription, int maxCount) {
        localItemsLock.writeLock().lock();
        try {
            // The device might have been removed while the subscription request was being processed, nothing would
            // remove its subscription then
            Device root = subscription.getService().getDevice().getRoot();
            return localItems.get(root.getIdentity().getUdn(), true) == root
                    && localItems.getSubscriptionItems().size() < maxCount && localItems.addSubscription(subscription);
        } finally {
            localItemsLock.writeLock().unlock();
        }
    }

    @Override
    public boolean updateLocalSubscription(LocalGENASubscription subscription) {
        localItemsLock.writeLock().lock();
        try {
            return localItems.updateSubscription(subscription);
        } finally {
            localItemsLock.writeLock().unlock();
        }
    }

    @Override
    public boolean removeLocalSubscription(LocalGENASubscription subscription) {
        localItemsLock.writeLock().lock();
        try {
            return localItems.removeSubscription(subscription);
        } finally {
            localItemsLock.writeLock().unlock();
        }
    }

    @Override
    public void addRemoteSubscription(RemoteGENASubscription subscription) {
        remoteItemsLock.writeLock().lock();
        try {
            remoteItems.addSubscription(subscription);
        } finally {
            remoteItemsLock.writeLock().unlock();
        }
    }

    @Override
    public boolean addRemoteSubscriptionIfDevicePresent(RemoteGENASubscription subscription) {
        remoteItemsLock.writeLock().lock();
        try {
            // The device might have been removed while the subscription request was outstanding, nothing
            // would remove (or deliver an event to) its subscription then
            RemoteService service = subscription.getService();
            RemoteDevice root = service.getDevice().getRoot();
            RemoteDevice registered = remoteItems.get(root.getIdentity().getUdn(), true);
            if (registered != root && (registered == null || !registered.isSameRegistration(root)
                    || !hasUnchangedSubscriptionEndpoint(registered, service))) {
                return false;
            }
            return remoteItems.addSubscription(subscription);
        } finally {
            remoteItemsLock.writeLock().unlock();
        }
    }

    boolean hasUnchangedSubscriptionEndpoint(RemoteDevice registered, RemoteService original) {
        RemoteDevice owner = registered.findDevice(original.getDevice().getIdentity().getUdn());
        if (owner == null) {
            return false;
        }
        for (RemoteService service : owner.getServices()) {
            if (service != null && service.getServiceId().equals(original.getServiceId())
                    && service.getServiceType().equals(original.getServiceType())) {
                try {
                    return owner.normalizeURI(service.getEventSubscriptionURI()).toExternalForm().equals(
                            original.getDevice().normalizeURI(original.getEventSubscriptionURI()).toExternalForm());
                } catch (IllegalArgumentException e) {
                    return false;
                }
            }
        }
        return false;
    }

    boolean removeRemoteSubscriptionIfCurrent(RegistryItem<String, RemoteGENASubscription> expected) {
        remoteItemsLock.writeLock().lock();
        try {
            return remoteItems.removeSubscriptionIfCurrent(expected);
        } finally {
            remoteItemsLock.writeLock().unlock();
        }
    }

    @Override
    public RemoteGENASubscription getRemoteSubscription(String subscriptionId) {
        remoteItemsLock.readLock().lock();
        try {
            return remoteItems.getSubscription(subscriptionId);
        } finally {
            remoteItemsLock.readLock().unlock();
        }
    }

    @Override
    public void updateRemoteSubscription(RemoteGENASubscription subscription) {
        remoteItemsLock.writeLock().lock();
        try {
            remoteItems.updateSubscription(subscription);
        } finally {
            remoteItemsLock.writeLock().unlock();
        }
    }

    @Override
    public void removeRemoteSubscription(RemoteGENASubscription subscription) {
        remoteItemsLock.writeLock().lock();
        try {
            remoteItems.removeSubscription(subscription);
        } finally {
            remoteItemsLock.writeLock().unlock();
        }
    }

    /* ############################################################################################################ */

    @Override
    public void advertiseLocalDevices() {
        localItemsLock.readLock().lock();
        try {
            localItems.advertiseLocalDevices();
        } finally {
            localItemsLock.readLock().unlock();
        }
    }

    /* ############################################################################################################ */

    // When you call this, make sure you have the Router lock before this lock is obtained!
    @Override
    public void shutdown() {
        logger.trace("Shutting down registry...");

        synchronized (lock) {
            if (registryMaintainer != null) {
                registryMaintainer.stop();
            }
        }

        // Final cleanup run to flush out pending executions which might
        // not have been caught by the maintainer before it stopped
        logger.trace("Executing final pending operations on shutdown");
        runPendingExecutions(false);

        for (RegistryListener listener : registryListeners) {
            listener.beforeShutdown(this);
        }

        for (RegistryItem<URI, Resource> resourceItem : resourceItems.values()) {
            resourceItem.getItem().shutdown();
        }

        unsubscribeRemoteSubscriptions();

        List<RemoteGENASubscription> remoteSubscriptions = new ArrayList<>();
        remoteItemsLock.writeLock().lock();
        try {
            for (RegistryItem<String, RemoteGENASubscription> item : remoteItems.getSubscriptionItems()) {
                remoteSubscriptions.add(item.getItem());
            }
            remoteItems.shutdown();
        } finally {
            remoteItemsLock.writeLock().unlock();
        }

        // Not on an executor and not while holding the lock, for the same reasons as the incoming subscriptions below
        logger.trace("Ending the remaining outgoing subscriptions to remote devices during shutdown");
        for (RemoteGENASubscription remoteSubscription : remoteSubscriptions) {
            try {
                remoteSubscription.end(CancelReason.UNSUBSCRIBE_FAILED, null);
            } catch (RuntimeException e) {
                logger.warn("Failed to end remote subscription during shutdown: {}",
                        ModelUtil.toDiagnosticString(remoteSubscription.getSubscriptionId()), e);
            }
        }

        List<LocalGENASubscription> localSubscriptions = new ArrayList<>();
        localItemsLock.writeLock().lock();
        try {
            for (RegistryItem<String, LocalGENASubscription> item : localItems.getSubscriptionItems()) {
                localSubscriptions.add(item.getItem());
            }
            localItems.shutdown();
        } finally {
            localItemsLock.writeLock().unlock();
        }

        // End the incoming subscriptions, this removes them as listeners from their service. The service belongs to
        // the application and outlives this registry, it might be published again on another UPnP stack. Not on an
        // executor as they are shut down next, and not while holding the lock as ended() can be application code.
        logger.trace("Ending all incoming subscriptions to local devices during shutdown");
        for (LocalGENASubscription localSubscription : localSubscriptions) {
            try {
                localSubscription.end(CancelReason.DEVICE_WAS_REMOVED);
            } catch (RuntimeException e) {
                logger.warn("Failed to end local subscription during shutdown: {}",
                        localSubscription.getSubscriptionId(), e);
            }
        }

        for (RegistryListener listener : registryListeners) {
            listener.afterShutdown();
        }
    }

    /**
     * Cancels all outgoing subscriptions during shutdown, each with its own unsubscribe request.
     * <p>
     * A request blocks until the device has answered or the stream client has given up waiting for it. The requests
     * are therefore sent by several threads, for a limited time, and not while holding the lock of the remote items,
     * which every request needs to remove its subscription. {@link #shutdown()} ends the subscriptions that are left
     * without a request.
     * </p>
     */
    private void unsubscribeRemoteSubscriptions() {
        logger.trace("Cancelling all outgoing subscriptions to remote devices during shutdown");
        List<RemoteGENASubscription> remoteSubscriptions = new ArrayList<>();
        remoteItemsLock.readLock().lock();
        try {
            for (RegistryItem<String, RemoteGENASubscription> item : remoteItems.getSubscriptionItems()) {
                remoteSubscriptions.add(item.getItem());
            }
        } finally {
            remoteItemsLock.readLock().unlock();
        }
        if (remoteSubscriptions.isEmpty()) {
            return;
        }

        long limit = TimeUnit.SECONDS.toNanos(getUnsubscribeTimeoutSeconds());
        if (remoteItemsLock.isWriteLockedByCurrentThread()) {
            // A listener that is called without an executor, by the thread that changes the registry, can shut us
            // down while this thread holds the lock. No other thread could remove a subscription then.
            long start = System.nanoTime();
            for (RemoteGENASubscription remoteSubscription : remoteSubscriptions) {
                if (System.nanoTime() - start < limit) {
                    unsubscribe(remoteSubscription);
                }
            }
            return;
        }

        ExecutorService senders = Executors
                .newFixedThreadPool(Math.min(remoteSubscriptions.size(), MAX_UNSUBSCRIBE_THREADS), task -> {
                    Thread sender = new Thread(task, "jupnp-shutdown-unsubscribe");
                    sender.setDaemon(true);
                    return sender;
                });
        for (RemoteGENASubscription remoteSubscription : remoteSubscriptions) {
            senders.execute(() -> unsubscribe(remoteSubscription));
        }
        senders.shutdown();
        boolean finished = false;
        try {
            finished = senders.awaitTermination(limit, TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            // Stop waiting for the devices. This uses up the interruption, as it did when this thread sent the
            // requests: the remaining steps of the shutdown still have to be done, and the router skips its own if
            // it is interrupted.
            logger.debug("Interrupted while cancelling outgoing subscriptions");
        }
        if (!finished) {
            // An interrupted request is aborted and ends its subscription as failed
            int notSent = senders.shutdownNow().size();
            logger.debug("Devices didn't answer in time, {} outgoing subscriptions are not cancelled", notSent);
            try {
                senders.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                logger.debug("Interrupted while aborting unsubscribe requests");
            }
        }
    }

    /**
     * @return The time limit for cancelling all outgoing subscriptions during shutdown, it should be longer than the
     *         timeout of a single request. Defaults to 5 seconds more than
     *         {@link Router#getStreamRequestTimeoutSeconds()}, and at least 15 seconds.
     */
    protected int getUnsubscribeTimeoutSeconds() {
        Router router = getUpnpService().getRouter();
        int requestTimeout = router == null ? 0 : router.getStreamRequestTimeoutSeconds();
        return (int) Math.min(Integer.MAX_VALUE, Math.max(15L, requestTimeout + 5L));
    }

    private void unsubscribe(RemoteGENASubscription remoteSubscription) {
        try {
            // This will remove the active subscription from the registry!
            getProtocolFactory().createSendingUnsubscribe(remoteSubscription).run();
        } catch (RuntimeException e) {
            logger.warn("Failed to cancel remote subscription during shutdown: {}",
                    ModelUtil.toDiagnosticString(remoteSubscription.getSubscriptionId()), e);
        }
    }

    @Override
    public void pause() {
        synchronized (lock) {
            if (registryMaintainer != null) {
                logger.trace("Pausing registry maintenance");
                runPendingExecutions(true);
                registryMaintainer.stop();
                registryMaintainer = null;
            }
        }
    }

    @Override
    public void resume() {
        synchronized (lock) {
            if (registryMaintainer == null) {
                logger.trace("Resuming registry maintenance");
                remoteItemsLock.writeLock().lock();
                try {
                    localItemsLock.readLock().lock();
                    try {
                        remoteItems.resume();
                    } finally {
                        localItemsLock.readLock().unlock();
                    }
                } finally {
                    remoteItemsLock.writeLock().unlock();
                }

                RegistryMaintainer nextMaintainer = createRegistryMaintainer();
                if (nextMaintainer != null) {
                    getConfiguration().getRegistryMaintainerExecutor().execute(nextMaintainer);
                }
                registryMaintainer = nextMaintainer;
            }
        }
    }

    @Override
    public boolean isPaused() {
        synchronized (lock) {
            return registryMaintainer == null;
        }
    }

    /* ############################################################################################################ */

    void maintain() {

        logger.trace("Maintaining registry...");

        // Remove expired resources
        for (RegistryItem<URI, Resource> item : resourceItems.values()) {
            if (item.getExpirationDetails().hasExpired()) {
                synchronized (resourceItems) {
                    if (resourceItems.get(item.getKey()) == item) {
                        logger.trace("Removing expired resource: {}", item);
                        resourceItems.remove(item.getKey());
                        customResourcePaths.remove(item.getKey());
                    }
                }
            }
        }

        // Let each resource do its own maintenance
        synchronized (pendingExecutions) {
            for (RegistryItem<URI, Resource> resourceItem : resourceItems.values()) {
                resourceItem.getItem().maintain(pendingExecutions, resourceItem.getExpirationDetails());
            }
        }

        // These add all their operations to the pendingExecutions queue
        remoteItemsLock.writeLock().lock();
        try {
            remoteItems.maintain();
        } finally {
            remoteItemsLock.writeLock().unlock();
        }

        localItemsLock.writeLock().lock();
        try {
            localItems.maintain();
        } finally {
            localItemsLock.writeLock().unlock();
        }

        // We now run the queue asynchronously so the maintenance thread can continue its loop undisturbed
        runPendingExecutions(true);
    }

    void executeAsyncProtocol(Runnable runnable) {
        synchronized (pendingExecutions) {
            pendingExecutions.add(runnable);
        }
    }

    void runPendingExecutions(boolean async) {
        // Only take the operations off the queue while holding its monitor, never execute them there: an operation
        // executed on this thread can need remoteItemsLock or localItemsLock, and the maintainer, which might still
        // be in its last run during shutdown, queues operations while it holds these locks
        List<Runnable> executions;
        synchronized (pendingExecutions) {
            executions = new ArrayList<>(pendingExecutions);
            pendingExecutions.clear();
        }

        logger.trace("Executing pending operations: {}", executions.size());
        for (Runnable execution : executions) {
            if (async) {
                getConfiguration().getAsyncProtocolExecutor().execute(execution);
            } else {
                execution.run();
            }
        }
    }

    /* ############################################################################################################ */

    public void printDebugLog() {
        if (logger.isTraceEnabled()) {
            logger.trace(
                    "====================================    REMOTE   ================================================");

            remoteItemsLock.readLock().lock();
            try {
                for (RemoteDevice remoteDevice : remoteItems.get()) {
                    logger.trace(remoteDevice.toString());
                }
            } finally {
                remoteItemsLock.readLock().unlock();
            }

            logger.trace(
                    "====================================    LOCAL    ================================================");

            localItemsLock.readLock().lock();
            try {
                for (LocalDevice localDevice : localItems.get()) {
                    logger.trace(localDevice.toString());
                }
            } finally {
                localItemsLock.readLock().unlock();
            }

            logger.trace(
                    "====================================  RESOURCES  ================================================");

            for (RegistryItem<URI, Resource> resourceItem : resourceItems.values()) {
                logger.trace(resourceItem.toString());
            }

            logger.trace(
                    "=================================================================================================");

        }
    }

    @Override
    public void registerPendingRemoteSubscription(RemoteGENASubscription subscription) {
        synchronized (pendingSubscriptionsLock) {
            if (pendingSubscriptionsLock.add(subscription)) {
                pendingSubscriptionsByService.merge(subscription.getService().getReference(), 1, Integer::sum);
            }
        }
    }

    @Override
    public void unregisterPendingRemoteSubscription(RemoteGENASubscription subscription) {
        synchronized (pendingSubscriptionsLock) {
            if (pendingSubscriptionsLock.remove(subscription)) {
                pendingSubscriptionsByService.computeIfPresent(subscription.getService().getReference(),
                        (service, count) -> count == 1 ? null : count - 1);
                pendingSubscriptionsLock.notifyAll();
            }
        }
    }

    @Override
    public RemoteGENASubscription getWaitRemoteSubscription(String subscriptionId) {
        return getWaitRemoteSubscription(subscriptionId, null);
    }

    @Override
    public RemoteGENASubscription getWaitRemoteSubscription(String subscriptionId, RemoteService service) {
        ServiceReference reference = service == null ? null : service.getReference();
        synchronized (pendingSubscriptionsLock) {
            RemoteGENASubscription subscription = getRemoteSubscription(subscriptionId);
            if (subscription != null) {
                return reference == null || reference.equals(subscription.getService().getReference()) ? subscription
                        : null;
            }
            // An event may wait only for pending subscriptions to its own callback service, and only a few events
            // per pending subscription. The caller uses hasPendingRemoteSubscription() to tell an event that could
            // not wait, or not long enough, from an event with an invalid subscription identifier.
            if (pendingSubscriptionWaiters.getOrDefault(reference, 0) >= PENDING_EVENT_WAITERS_PER_SUBSCRIPTION
                    * getPendingSubscriptionCount(reference)) {
                return null;
            }
            pendingSubscriptionWaiters.merge(reference, 1, Integer::sum);
            long deadline = System.nanoTime() + getPendingEventWaitNanos();
            try {
                while (getPendingSubscriptionCount(reference) > 0) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) {
                        break;
                    }
                    TimeUnit.NANOSECONDS.timedWait(pendingSubscriptionsLock, remaining);
                    subscription = getRemoteSubscription(subscriptionId);
                    if (subscription != null) {
                        return reference == null || reference.equals(subscription.getService().getReference())
                                ? subscription
                                : null;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                pendingSubscriptionWaiters.computeIfPresent(reference, (key, count) -> count == 1 ? null : count - 1);
            }
            return null;
        }
    }

    @Override
    public boolean hasPendingRemoteSubscription(RemoteService service) {
        synchronized (pendingSubscriptionsLock) {
            return getPendingSubscriptionCount(service == null ? null : service.getReference()) > 0;
        }
    }

    /**
     * @return The time in nanoseconds an event with an unknown subscription identifier waits at most for the pending
     *         subscription procedures of its service.
     */
    protected long getPendingEventWaitNanos() {
        return PENDING_EVENT_WAIT_NANOS;
    }

    private int getPendingSubscriptionCount(ServiceReference service) {
        return service == null ? pendingSubscriptionsLock.size()
                : pendingSubscriptionsByService.getOrDefault(service, 0);
    }
}
