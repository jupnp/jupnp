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
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Dictionary;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.jupnp.model.UnsupportedDataException;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.RemoteGENASubscription;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.ManufacturerDetails;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.meta.StateVariable;
import org.jupnp.model.meta.StateVariableTypeDetails;
import org.jupnp.model.state.StateVariableValue;
import org.jupnp.model.types.Datatype;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDAServiceId;
import org.jupnp.model.types.UDAServiceType;
import org.jupnp.model.types.UDN;
import org.jupnp.osgi.impl.UPnPDeviceImpl;
import org.jupnp.osgi.impl.UPnPServiceImpl;

class UPnPEventListenerSubscriptionCallbackTest {

    private final List<Dictionary<?, ?>> events = new ArrayList<>();

    @Test
    void deliversCurrentValues() throws Exception {
        String[] names = { "Status", "Target" };
        RemoteGENASubscription subscription = subscribe(names);
        subscription.eventReceived();

        assertEquals(1, events.size());
        assertEquals(2, events.get(0).size());
        assertEquals("value of Status", events.get(0).get("Status"));
        assertEquals("value of Target", events.get(0).get("Target"));
    }

    @Test
    void stateVariableNamesWithOneHashCodeAreHandledInLinearTime() {
        // The names are chosen by the remote device. "Aa" and "BB" have the same hash code, and so have all strings
        // that are made of the same number of them
        String[] names = new String[1 << 16];
        for (int i = 0; i < names.length; i++) {
            StringBuilder name = new StringBuilder();
            for (int bit = 0; bit < 16; bit++) {
                name.append((i >> bit & 1) == 0 ? "Aa" : "BB");
            }
            names[i] = name.toString();
        }
        assertEquals(names[0].hashCode(), names[names.length - 1].hashCode());

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            RemoteGENASubscription subscription = subscribe(names);
            subscription.eventReceived();
        });

        assertEquals(1, events.size());
        assertEquals(names.length, events.get(0).size());
        assertEquals("value of " + names[1], events.get(0).get(names[1]));
    }

    /**
     * @return a subscription to a service with these state variables, which has received a value for each of them and
     *         hands its events to the callback under test.
     */
    private RemoteGENASubscription subscribe(String[] names) throws Exception {
        StateVariable<RemoteService>[] stateVariables = new StateVariable[names.length];
        for (int i = 0; i < names.length; i++) {
            stateVariables[i] = new StateVariable<>(names[i],
                    new StateVariableTypeDetails(Datatype.Builtin.STRING.getDatatype()));
        }
        RemoteService service = new RemoteService(new UDAServiceType("SwitchPower", 1), new UDAServiceId("SwitchPower"),
                URI.create("scpd.xml"), URI.create("control"), URI.create("events"), null, stateVariables);
        RemoteDevice device = new RemoteDevice(
                new RemoteDeviceIdentity(new UDN("UPnPEventListenerSubscriptionCallbackTest"), 1800,
                        new URL("http://127.0.0.1:8080/device.xml"), null, null),
                new UDADeviceType("BinaryLight", 1), new DeviceDetails("Light", new ManufacturerDetails("jUPnP")),
                service);

        UPnPDeviceImpl osgiDevice = new UPnPDeviceImpl(device);
        UPnPEventListenerSubscriptionCallback callback = new UPnPEventListenerSubscriptionCallback(osgiDevice,
                (UPnPServiceImpl) osgiDevice.getServices()[0],
                (deviceId, serviceId, dictionary) -> events.add(dictionary));

        RemoteGENASubscription subscription = new RemoteGENASubscription(service, 1800) {
            @Override
            public void established() {
            }

            @Override
            public void eventReceived() {
                callback.eventReceived(this);
            }

            @Override
            public void invalidMessage(UnsupportedDataException e) {
            }

            @Override
            public void failed(UpnpResponse responseStatus) {
            }

            @Override
            public void ended(CancelReason reason, UpnpResponse responseStatus) {
            }

            @Override
            public void eventsMissed(int numberOfMissedEvents) {
            }
        };
        for (StateVariable<RemoteService> stateVariable : stateVariables) {
            subscription.getCurrentValues().put(stateVariable.getName(),
                    new StateVariableValue<>(stateVariable, "value of " + stateVariable.getName()));
        }
        return subscription;
    }
}
