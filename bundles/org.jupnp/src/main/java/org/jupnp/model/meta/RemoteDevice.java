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
package org.jupnp.model.meta;

import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import org.jupnp.model.Namespace;
import org.jupnp.model.ValidationException;
import org.jupnp.model.resource.Resource;
import org.jupnp.model.resource.ServiceEventCallbackResource;
import org.jupnp.model.types.DeviceType;
import org.jupnp.model.types.ServiceId;
import org.jupnp.model.types.ServiceType;
import org.jupnp.model.types.UDN;
import org.jupnp.util.URIUtil;

/**
 * The metadata of a device that was discovered on the network.
 *
 * @author Christian Bauer
 */
public class RemoteDevice extends Device<RemoteDeviceIdentity, RemoteDevice, RemoteService>
        implements Comparable<RemoteDevice> {

    private volatile DescriptorRetry descriptorRetry;
    private Object registration = new Object();

    /** Keeps in-flight operations on an unchanged service valid during progressive descriptor hydration. */
    public void continueRegistrationOf(RemoteDevice previous) {
        registration = previous.registration;
    }

    public boolean isSameRegistration(RemoteDevice other) {
        return registration == other.registration;
    }

    /**
     * Progress through service descriptor discovery for a registered, partially described root device.
     */
    public static final class DescriptorRetry {
        public final long nextAttemptNanos;
        public final int nextServiceIndex;
        public final int describedServices;

        public DescriptorRetry(long nextAttemptNanos, int nextServiceIndex, int describedServices) {
            this.nextAttemptNanos = nextAttemptNanos;
            this.nextServiceIndex = nextServiceIndex;
            this.describedServices = describedServices;
        }

        public boolean isDue(long now) {
            return now - nextAttemptNanos >= 0;
        }
    }

    public DescriptorRetry getDescriptorRetry() {
        return descriptorRetry;
    }

    public void setDescriptorRetry(DescriptorRetry descriptorRetry) {
        this.descriptorRetry = descriptorRetry;
    }

    public RemoteDevice(RemoteDeviceIdentity identity) throws ValidationException {
        super(identity);
    }

    public RemoteDevice(RemoteDeviceIdentity identity, DeviceType type, DeviceDetails details, RemoteService service)
            throws ValidationException {
        super(identity, type, details, null, new RemoteService[] { service });
    }

    public RemoteDevice(RemoteDeviceIdentity identity, DeviceType type, DeviceDetails details, RemoteService service,
            RemoteDevice embeddedDevice) throws ValidationException {
        super(identity, type, details, null, new RemoteService[] { service }, new RemoteDevice[] { embeddedDevice });
    }

    public RemoteDevice(RemoteDeviceIdentity identity, DeviceType type, DeviceDetails details, RemoteService[] services)
            throws ValidationException {
        super(identity, type, details, null, services);
    }

    public RemoteDevice(RemoteDeviceIdentity identity, DeviceType type, DeviceDetails details, RemoteService[] services,
            RemoteDevice[] embeddedDevices) throws ValidationException {
        super(identity, type, details, null, services, embeddedDevices);
    }

    public RemoteDevice(RemoteDeviceIdentity identity, DeviceType type, DeviceDetails details, Icon icon,
            RemoteService service) throws ValidationException {
        super(identity, type, details, new Icon[] { icon }, new RemoteService[] { service });
    }

    public RemoteDevice(RemoteDeviceIdentity identity, DeviceType type, DeviceDetails details, Icon icon,
            RemoteService service, RemoteDevice embeddedDevice) throws ValidationException {
        super(identity, type, details, new Icon[] { icon }, new RemoteService[] { service },
                new RemoteDevice[] { embeddedDevice });
    }

    public RemoteDevice(RemoteDeviceIdentity identity, DeviceType type, DeviceDetails details, Icon icon,
            RemoteService[] services) throws ValidationException {
        super(identity, type, details, new Icon[] { icon }, services);
    }

    public RemoteDevice(RemoteDeviceIdentity identity, DeviceType type, DeviceDetails details, Icon icon,
            RemoteService[] services, RemoteDevice[] embeddedDevices) throws ValidationException {
        super(identity, type, details, new Icon[] { icon }, services, embeddedDevices);
    }

    public RemoteDevice(RemoteDeviceIdentity identity, DeviceType type, DeviceDetails details, Icon[] icons,
            RemoteService service) throws ValidationException {
        super(identity, type, details, icons, new RemoteService[] { service });
    }

    public RemoteDevice(RemoteDeviceIdentity identity, DeviceType type, DeviceDetails details, Icon[] icons,
            RemoteService service, RemoteDevice embeddedDevice) throws ValidationException {
        super(identity, type, details, icons, new RemoteService[] { service }, new RemoteDevice[] { embeddedDevice });
    }

    public RemoteDevice(RemoteDeviceIdentity identity, DeviceType type, DeviceDetails details, Icon[] icons,
            RemoteService[] services) throws ValidationException {
        super(identity, type, details, icons, services);
    }

    public RemoteDevice(RemoteDeviceIdentity identity, DeviceType type, DeviceDetails details, Icon[] icons,
            RemoteService[] services, RemoteDevice[] embeddedDevices) throws ValidationException {
        super(identity, type, details, icons, services, embeddedDevices);
    }

    public RemoteDevice(RemoteDeviceIdentity identity, UDAVersion version, DeviceType type, DeviceDetails details,
            Icon[] icons, RemoteService[] services, RemoteDevice[] embeddedDevices) throws ValidationException {
        super(identity, version, type, details, icons, services, embeddedDevices);
    }

    @Override
    public RemoteService[] getServices() {
        return this.services != null ? this.services : new RemoteService[0];
    }

    @Override
    public RemoteDevice[] getEmbeddedDevices() {
        return this.embeddedDevices != null ? this.embeddedDevices : new RemoteDevice[0];
    }

    public URL normalizeURI(URI relativeOrAbsoluteURI) {

        // TODO: I have one device (Netgear 834DG DSL Router) that sends a <URLBase>, and even that is wrong (port)!
        // This can be fixed by "re-enabling" UPnP in the upnpService after a reboot, it will then use the right port...
        // return URIUtil.createAbsoluteURL(getDescriptorURL(), relativeOrAbsoluteURI);

        if (getDetails() != null && getDetails().getBaseURL() != null) {
            // If we have an <URLBase>, all URIs are relative to it
            return URIUtil.createAbsoluteURL(getDetails().getBaseURL(), relativeOrAbsoluteURI);
        } else {
            // Otherwise, they are relative to the descriptor location
            return URIUtil.createAbsoluteURL(getIdentity().getDescriptorURL(), relativeOrAbsoluteURI);
        }
    }

    /**
     * Normalizes the URI of a service endpoint (SCPDURL, controlURL, eventSubURL) of this device.
     * <p>
     * In addition to {@link #normalizeURI(URI)}, this requires the resulting URL to be on the IP address we
     * retrieved the device descriptor from. The descriptor is untrusted input, and an absolute service
     * URL or a <code>URLBase</code> naming some other host would otherwise make us send SOAP actions and
     * GENA subscriptions to a host of the device's choosing, e.g. a service only reachable from this
     * machine.
     * </p>
     * <p>
     * The device descriptor location therefore has to use an IP address, and the service URL the same IP
     * address. A host name would be resolved again for every connection, and the HTTP clients try the other
     * addresses of a name when connecting fails: a name resolving to the device and to a loopback address, or
     * re-pointed later, would direct the requests elsewhere although all URLs use the same name. The addresses are
     * compared, not their spelling, so a compressed and an expanded IPv6 address match, see
     * {@link URIUtil#parseIPLiteral(String)}. An IPv6 address with a zone ID (e.g. <code>[fe80::1%25eth0]</code>)
     * is not accepted: the zone names a network interface of this host, which the device can't know, and how it
     * is interpreted depends on the platform. The port is deliberately not compared, see
     * {@link #normalizeURI(URI)}; with the IP address fixed, another port only reaches the device itself.
     * </p>
     *
     * @param relativeOrAbsoluteURI The service URI as found in the device descriptor.
     * @return The absolute URL of the service endpoint, on the IP address of the device descriptor.
     * @throws IllegalArgumentException If the URI can't be normalized, the device descriptor location does not use
     *             an IP address, or the resulting URL is not on this IP address.
     */
    public URL normalizeServiceURI(URI relativeOrAbsoluteURI) throws IllegalArgumentException {
        URL url = normalizeURI(relativeOrAbsoluteURI);
        URL descriptorURL = getIdentity().getDescriptorURL();
        InetAddress descriptorAddress = getIPAddress(descriptorURL);
        if (descriptorAddress == null) {
            throw new IllegalArgumentException("Service URLs are only accepted when the device descriptor location"
                    + " uses an IP address, not a host name (" + descriptorURL + "): " + url);
        }
        if (!descriptorAddress.equals(getIPAddress(url))) {
            throw new IllegalArgumentException(
                    "Service URL is not on the IP address of the device descriptor (" + descriptorURL + "): " + url);
        }
        return url;
    }

    /**
     * @return The address of a URL whose host is an IP literal without zone ID, otherwise <code>null</code>.
     */
    private static InetAddress getIPAddress(URL url) {
        if (url == null || url.getHost().indexOf('%') >= 0) {
            return null;
        }
        return URIUtil.parseIPLiteral(url.getHost());
    }

    @Override
    public RemoteDevice newInstance(UDN udn, UDAVersion version, DeviceType type, DeviceDetails details, Icon[] icons,
            RemoteService[] services, List<RemoteDevice> embeddedDevices) throws ValidationException {
        return new RemoteDevice(new RemoteDeviceIdentity(udn, getIdentity()), version, type, details, icons, services,
                !embeddedDevices.isEmpty() ? embeddedDevices.toArray(new RemoteDevice[embeddedDevices.size()]) : null);
    }

    @Override
    public RemoteService newInstance(ServiceType serviceType, ServiceId serviceId, URI descriptorURI, URI controlURI,
            URI eventSubscriptionURI, Action<RemoteService>[] actions, StateVariable<RemoteService>[] stateVariables)
            throws ValidationException {
        return new RemoteService(serviceType, serviceId, descriptorURI, controlURI, eventSubscriptionURI, actions,
                stateVariables);
    }

    @Override
    public RemoteDevice[] toDeviceArray(Collection<RemoteDevice> col) {
        return col.toArray(new RemoteDevice[col.size()]);
    }

    @Override
    public RemoteService[] newServiceArray(int size) {
        return new RemoteService[size];
    }

    @Override
    public RemoteService[] toServiceArray(Collection<RemoteService> col) {
        return col.toArray(new RemoteService[col.size()]);
    }

    @Override
    public Resource[] discoverResources(Namespace namespace) {
        List<Resource> discovered = new ArrayList<>();

        // Services
        for (RemoteService service : getServices()) {
            if (service == null) {
                continue;
            }
            discovered.add(new ServiceEventCallbackResource(namespace.getEventCallbackPath(service), service));
        }

        // Embedded devices
        if (hasEmbeddedDevices()) {
            for (Device embeddedDevice : getEmbeddedDevices()) {
                if (embeddedDevice == null) {
                    continue;
                }
                discovered.addAll(Arrays.asList(embeddedDevice.discoverResources(namespace)));
            }
        }

        return discovered.toArray(new Resource[discovered.size()]);
    }

    @Override
    public RemoteDevice getRoot() {
        if (isRoot()) {
            return this;
        }
        RemoteDevice current = this;
        while (current.getParentDevice() != null) {
            current = current.getParentDevice();
        }
        return current;
    }

    @Override
    public RemoteDevice findDevice(UDN udn) {
        return find(udn, this);
    }

    /**
     * Orders remote devices by their UDN, consistent with {@link #equals(Object)}.
     * <p>
     * The UDN, and with it the {@link #hashCode()}, is chosen by the remote device. Hash-based collections use this
     * ordering for devices with the same hash code, so that adding or finding a device does not have to compare it
     * with every other device that was given a colliding UDN.
     * </p>
     */
    @Override
    public int compareTo(RemoteDevice other) {
        return getIdentity().getUdn().getIdentifierString()
                .compareTo(other.getIdentity().getUdn().getIdentifierString());
    }
}
