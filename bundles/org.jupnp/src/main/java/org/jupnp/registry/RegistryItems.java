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

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.jupnp.UpnpServiceConfiguration;
import org.jupnp.model.ValidationException;
import org.jupnp.model.gena.GENASubscription;
import org.jupnp.model.meta.Device;
import org.jupnp.model.resource.Resource;
import org.jupnp.model.types.DeviceType;
import org.jupnp.model.types.ServiceType;
import org.jupnp.model.types.UDN;

/**
 * Internal class, required by {@link RegistryImpl}.
 *
 * @author Christian Bauer
 */
abstract class RegistryItems<D extends Device, S extends GENASubscription> {

    protected final RegistryImpl registry;

    // Root devices by UDN, and the embedded devices of their graphs by UDN and then by the UDN of their root device.
    // Every received SSDP message looks up a device, so that must not walk all registered device graphs. The keys
    // are the identifier strings: remote devices choose their UDN, and a HashMap only copes with many keys of the
    // same hash code if the keys are Comparable.
    protected final Map<String, RegistryItem<UDN, D>> deviceItems = new HashMap<>();
    private final Map<String, Map<String, D>> embeddedDevices = new HashMap<>();
    protected final Set<RegistryItem<String, S>> subscriptionItems = new HashSet<>();

    RegistryItems(RegistryImpl registry) {
        this.registry = registry;
    }

    /**
     * @return The items of all registered root devices, use {@link #addDeviceItem(RegistryItem)} and
     *         {@link #removeDeviceItem(UDN)} to modify them.
     */
    Collection<RegistryItem<UDN, D>> getDeviceItems() {
        return Collections.unmodifiableCollection(deviceItems.values());
    }

    /**
     * Registers the item of a root device, replacing the item registered under the same UDN.
     */
    void addDeviceItem(RegistryItem<UDN, D> item) {
        String rootKey = item.getKey().getIdentifierString();
        RegistryItem<UDN, D> replacedItem = deviceItems.put(rootKey, item);
        if (replacedItem != null) {
            if (replacedItem.getItem() == item.getItem()) {
                // Same device graph, only the expiration details are new
                return;
            }
            removeEmbeddedDevices(rootKey, replacedItem.getItem());
        }
        addEmbeddedDevices(rootKey, item.getItem());
    }

    /**
     * @return <tt>true</tt> if the item of a root device was registered under the given UDN and has been removed.
     */
    boolean removeDeviceItem(UDN udn) {
        String rootKey = udn.getIdentifierString();
        RegistryItem<UDN, D> removedItem = deviceItems.remove(rootKey);
        if (removedItem == null) {
            return false;
        }
        removeEmbeddedDevices(rootKey, removedItem.getItem());
        return true;
    }

    private void addEmbeddedDevices(String rootKey, D device) {
        if (device.hasEmbeddedDevices()) {
            for (D embeddedDevice : (D[]) device.getEmbeddedDevices()) {
                if (embeddedDevice == null) {
                    continue;
                }
                embeddedDevices.computeIfAbsent(embeddedDevice.getIdentity().getUdn().getIdentifierString(),
                        key -> new LinkedHashMap<>(1)).putIfAbsent(rootKey, embeddedDevice);
                addEmbeddedDevices(rootKey, embeddedDevice);
            }
        }
    }

    private void removeEmbeddedDevices(String rootKey, D device) {
        if (device.hasEmbeddedDevices()) {
            for (D embeddedDevice : (D[]) device.getEmbeddedDevices()) {
                if (embeddedDevice == null) {
                    continue;
                }
                String key = embeddedDevice.getIdentity().getUdn().getIdentifierString();
                Map<String, D> devices = embeddedDevices.get(key);
                if (devices != null && devices.remove(rootKey) != null && devices.isEmpty()) {
                    embeddedDevices.remove(key);
                }
                removeEmbeddedDevices(rootKey, embeddedDevice);
            }
        }
    }

    Set<RegistryItem<String, S>> getSubscriptionItems() {
        return subscriptionItems;
    }

    abstract void add(D device);

    abstract boolean remove(final D device);

    abstract void removeAll();

    abstract void maintain();

    abstract void shutdown();

    /**
     * Returns root and embedded devices registered under the given UDN.
     *
     * @param udn A unique device name.
     * @param rootOnly Set to true if only root devices (no embedded) should be searched
     * @return The registered root device with the given UDN. If there is none and embedded devices are searched,
     *         the embedded device with the given UDN of the root device that was registered first. <tt>null</tt> if
     *         no device with the given UDN has been registered.
     */
    D get(UDN udn, boolean rootOnly) {
        if (udn == null) {
            return null;
        }
        RegistryItem<UDN, D> item = deviceItems.get(udn.getIdentifierString());
        if (item != null) {
            return item.getItem();
        }
        if (!rootOnly) {
            Map<String, D> devices = embeddedDevices.get(udn.getIdentifierString());
            if (devices != null) {
                return devices.values().iterator().next();
            }
        }
        return null;
    }

    /**
     * @param udn A unique device name.
     * @return The embedded devices with the given UDN of all registered device graphs, in the order in which their
     *         root devices were registered. Several device graphs can embed a device with the same UDN. This is a
     *         view, do not add or remove devices while iterating it.
     */
    Collection<D> getEmbedded(UDN udn) {
        Map<String, D> devices = udn == null ? null : embeddedDevices.get(udn.getIdentifierString());
        if (devices == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableCollection(devices.values());
    }

    /**
     * Returns all devices (root or embedded) with a compatible type.
     * <p>
     * This routine will check compatible versions, as described by the UDA.
     * </p>
     *
     * @param deviceType The minimum device type required.
     * @return Any registered root or embedded device with a compatible type.
     */
    Collection<D> get(DeviceType deviceType) {
        Collection<D> devices = new HashSet<>();
        for (RegistryItem<UDN, D> item : deviceItems.values()) {
            D[] d = (D[]) item.getItem().findDevices(deviceType);
            if (d != null) {
                devices.addAll(Arrays.asList(d));
            }
        }
        return devices;
    }

    /**
     * Returns all devices (root or embedded) which have at least one matching service.
     *
     * @param serviceType The type of service to search for.
     * @return Any registered root or embedded device with at least one matching service.
     */
    Collection<D> get(ServiceType serviceType) {
        Collection<D> devices = new HashSet<>();
        for (RegistryItem<UDN, D> item : deviceItems.values()) {

            D[] d = (D[]) item.getItem().findDevices(serviceType);
            if (d != null) {
                devices.addAll(Arrays.asList(d));
            }
        }
        return devices;
    }

    Collection<D> get() {
        Collection<D> devices = new HashSet<>();
        for (RegistryItem<UDN, D> item : deviceItems.values()) {
            devices.add(item.getItem());
        }
        return devices;
    }

    boolean contains(D device) {
        return contains(device.getIdentity().getUdn());
    }

    boolean contains(UDN udn) {
        return deviceItems.containsKey(udn.getIdentifierString());
    }

    boolean addSubscription(S subscription) {

        RegistryItem<String, S> subscriptionItem = new RegistryItem<>(subscription.getSubscriptionId(), subscription,
                subscription.getActualDurationSeconds());

        return subscriptionItems.add(subscriptionItem);
    }

    boolean updateSubscription(S subscription) {
        if (removeSubscription(subscription)) {
            addSubscription(subscription);
            return true;
        }
        return false;
    }

    boolean removeSubscription(S subscription) {
        // The identifier of an outgoing subscription is chosen by the remote host and not necessarily unique: only
        // remove (or replace, see updateSubscription) the item of this subscription, never the item of another
        // subscription that was given the same identifier
        if (getSubscription(subscription.getSubscriptionId()) != subscription) {
            return false;
        }
        return subscriptionItems.remove(new RegistryItem<String, S>(subscription.getSubscriptionId()));
    }

    S getSubscription(String subscriptionId) {
        for (RegistryItem<String, S> registryItem : subscriptionItems) {
            if (registryItem.getKey().equals(subscriptionId)) {
                return registryItem.getItem();
            }
        }
        return null;
    }

    Resource[] getResources(Device device) throws RegistrationException {
        UpnpServiceConfiguration config = registry.getConfiguration();
        if (config != null) {
            try {
                return config.getNamespace().getResources(device);
            } catch (ValidationException e) {
                throw new RegistrationException("Resource discover error", e);
            }
        } else {
            return new Resource[0];
        }
    }
}
