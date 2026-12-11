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
package org.jupnp.binding.staging;

import java.net.URI;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.jupnp.model.Constants;
import org.jupnp.model.ValidationError;
import org.jupnp.model.ValidationException;
import org.jupnp.model.meta.Device;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.Icon;
import org.jupnp.model.meta.ManufacturerDetails;
import org.jupnp.model.meta.ModelDetails;
import org.jupnp.model.meta.Service;
import org.jupnp.model.meta.UDAVersion;
import org.jupnp.model.types.DLNACaps;
import org.jupnp.model.types.DLNADoc;
import org.jupnp.model.types.DeviceType;
import org.jupnp.model.types.UDN;

/**
 * @author Christian Bauer
 */
public class MutableDevice {

    /**
     * How deep embedded devices may be nested below the root device of a descriptor, deeper descriptors are rejected.
     * The UDA does not define a limit, but real devices have one or two levels, and the device graph is processed
     * recursively and validated once per level.
     */
    public static final int MAX_EMBEDDED_DEVICE_DEPTH = 16;

    public UDN udn;
    public MutableUDAVersion udaVersion = new MutableUDAVersion();
    public URL baseURL;
    public String deviceType;
    public String friendlyName;
    public String manufacturer;
    public URI manufacturerURI;
    public String modelName;
    public String modelDescription;
    public String modelNumber;
    public URI modelURI;
    public String serialNumber;
    public String upc;
    public URI presentationURI;
    public List<DLNADoc> dlnaDocs = new ArrayList<>();
    public DLNACaps dlnaCaps;
    public List<MutableIcon> icons = new ArrayList<>();
    public List<MutableService> services = new ArrayList<>();
    public List<MutableDevice> embeddedDevices = new ArrayList<>();
    public MutableDevice parentDevice;

    public Device build(Device prototype) throws ValidationException {
        validateGraphSize();
        // Note how all embedded devices inherit the version and baseURL of the root!
        return build(prototype, createDeviceVersion(), baseURL);
    }

    /**
     * The descriptor is what a remote device says about itself, the device graph built from it is kept in the
     * registry: refuse descriptors which declare more devices, services and icons than any real device has.
     */
    protected void validateGraphSize() throws ValidationException {
        int size = 0;
        Deque<MutableDevice> devices = new ArrayDeque<>();
        devices.push(this);
        while (!devices.isEmpty() && size <= Constants.MAX_DESCRIPTOR_GRAPH_SIZE) {
            MutableDevice device = devices.pop();
            size += 1 + device.services.size() + device.icons.size();
            devices.addAll(device.embeddedDevices);
        }
        if (size > Constants.MAX_DESCRIPTOR_GRAPH_SIZE) {
            throw new ValidationException("Validation of device graph failed, call getErrors() on exception",
                    List.of(new ValidationError(getClass(), "embeddedDevices", "Descriptor declares more than "
                            + Constants.MAX_DESCRIPTOR_GRAPH_SIZE + " devices, services and icons")));
        }
    }

    public Device build(Device prototype, UDAVersion deviceVersion, URL baseURL) throws ValidationException {
        return build(prototype, deviceVersion, baseURL, 0);
    }

    private Device build(Device prototype, UDAVersion deviceVersion, URL baseURL, int depth)
            throws ValidationException {

        if (depth > MAX_EMBEDDED_DEVICE_DEPTH) {
            throw new ValidationException("Validation of device graph failed, call getErrors() on exception",
                    List.of(new ValidationError(getClass(), "embeddedDevices",
                            "Embedded devices are nested deeper than " + MAX_EMBEDDED_DEVICE_DEPTH + " levels")));
        }

        List<Device> embeddedDevicesList = new ArrayList<>();
        for (MutableDevice embeddedDevice : embeddedDevices) {
            embeddedDevicesList.add(embeddedDevice.build(prototype, deviceVersion, baseURL, depth + 1));
        }
        return prototype.newInstance(udn, deviceVersion, createDeviceType(), createDeviceDetails(baseURL),
                createIcons(), createServices(prototype), embeddedDevicesList);
    }

    public UDAVersion createDeviceVersion() {
        return new UDAVersion(udaVersion.major, udaVersion.minor);
    }

    public DeviceType createDeviceType() {
        return DeviceType.valueOf(deviceType);
    }

    public DeviceDetails createDeviceDetails(URL baseURL) {
        return new DeviceDetails(baseURL, friendlyName, new ManufacturerDetails(manufacturer, manufacturerURI),
                new ModelDetails(modelName, modelDescription, modelNumber, modelURI), serialNumber, upc,
                presentationURI, dlnaDocs.toArray(new DLNADoc[dlnaDocs.size()]), dlnaCaps);
    }

    public Icon[] createIcons() {
        Icon[] iconArray = new Icon[icons.size()];
        int i = 0;
        for (MutableIcon icon : icons) {
            iconArray[i++] = icon.build();
        }
        return iconArray;
    }

    public Service[] createServices(Device prototype) throws ValidationException {
        Service[] services = prototype.newServiceArray(this.services.size());
        int i = 0;
        for (MutableService service : this.services) {
            services[i++] = service.build(prototype);
        }
        return services;
    }
}
