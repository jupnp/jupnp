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
package org.jupnp.osgi.present;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.UpnpService;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.types.UDN;
import org.jupnp.osgi.util.OSGiContext;
import org.jupnp.registry.Registry;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceReference;
import org.osgi.service.upnp.UPnPAction;
import org.osgi.service.upnp.UPnPDevice;
import org.osgi.service.upnp.UPnPEventListener;
import org.osgi.service.upnp.UPnPIcon;
import org.osgi.service.upnp.UPnPService;
import org.osgi.service.upnp.UPnPStateVariable;

class UPnPDeviceTrackerTest {

    private static final String SERVICE_ID = "urn:upnp-org:serviceId:SwitchPower";

    private UPnPDevice osgiDevice;
    private final List<LocalDevice> exportedDevices = new ArrayList<>();
    private final List<Filter> eventListenerFilters = new ArrayList<>();
    private OSGiContext osgiContext;
    private UPnPDeviceTracker tracker;

    @BeforeEach
    void setUp() throws Exception {
        // What the tracker and the event listener of an exported service use of the OSGi framework
        BundleContext context = stub(BundleContext.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getService":
                    return osgiDevice;
                case "createFilter":
                    return FrameworkUtil.createFilter((String) args[0]);
                case "registerService":
                    eventListenerFilters.add((Filter) ((Dictionary) args[2]).get(UPnPEventListener.UPNP_FILTER));
                    return null;
                default:
                    throw new UnsupportedOperationException(method.getName());
            }
        });
        Registry registry = stub(Registry.class, (proxy, method, args) -> {
            if ("addDevice".equals(method.getName())) {
                exportedDevices.add((LocalDevice) args[0]);
                return null;
            }
            throw new UnsupportedOperationException(method.getName());
        });
        UpnpService upnpService = stub(UpnpService.class, (proxy, method, args) -> {
            if ("getRegistry".equals(method.getName())) {
                return registry;
            }
            throw new UnsupportedOperationException(method.getName());
        });

        osgiContext = new OSGiContext(context, upnpService);
        tracker = new UPnPDeviceTracker(context, upnpService,
                FrameworkUtil.createFilter("(" + UPnPDevice.UPNP_EXPORT + "=*)"));
    }

    @AfterEach
    void tearDown() {
        osgiContext.deactivate();
    }

    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }

    private LocalDevice export(String udn) {
        Dictionary<String, Object> descriptions = new Hashtable<>();
        descriptions.put(UPnPDevice.UPNP_EXPORT, "");
        descriptions.put(UPnPDevice.UDN, udn);
        descriptions.put(UPnPDevice.TYPE, "urn:schemas-upnp-org:device:BinaryLight:1");
        descriptions.put(UPnPDevice.FRIENDLY_NAME, "Lamp");
        descriptions.put(UPnPDevice.MANUFACTURER, "jUPnP");
        descriptions.put(UPnPDevice.MODEL_NAME, "Lamp");

        UPnPStateVariable status = new UPnPStateVariable() {
            @Override
            public String getName() {
                return "Status";
            }

            @Override
            public Class getJavaDataType() {
                return Boolean.class;
            }

            @Override
            public String getUPnPDataType() {
                return UPnPStateVariable.TYPE_BOOLEAN;
            }

            @Override
            public Object getDefaultValue() {
                return null;
            }

            @Override
            public String[] getAllowedValues() {
                return null;
            }

            @Override
            public Number getMinimum() {
                return null;
            }

            @Override
            public Number getMaximum() {
                return null;
            }

            @Override
            public Number getStep() {
                return null;
            }

            @Override
            public boolean sendsEvents() {
                return true;
            }
        };
        UPnPService service = new UPnPService() {
            @Override
            public String getId() {
                return SERVICE_ID;
            }

            @Override
            public String getType() {
                return "urn:schemas-upnp-org:service:SwitchPower:1";
            }

            @Override
            public String getVersion() {
                return "1";
            }

            @Override
            public UPnPAction getAction(String name) {
                return null;
            }

            @Override
            public UPnPAction[] getActions() {
                return null;
            }

            @Override
            public UPnPStateVariable[] getStateVariables() {
                return new UPnPStateVariable[] { status };
            }

            @Override
            public UPnPStateVariable getStateVariable(String name) {
                return status.getName().equals(name) ? status : null;
            }
        };
        osgiDevice = new UPnPDevice() {
            @Override
            public UPnPService getService(String serviceId) {
                return SERVICE_ID.equals(serviceId) ? service : null;
            }

            @Override
            public UPnPService[] getServices() {
                return new UPnPService[] { service };
            }

            @Override
            public UPnPIcon[] getIcons(String locale) {
                return null;
            }

            @Override
            public Dictionary getDescriptions(String locale) {
                return descriptions;
            }
        };

        tracker.addingService(stub(ServiceReference.class, (proxy, method, args) -> {
            throw new UnsupportedOperationException(method.getName());
        }));

        assertEquals(1, exportedDevices.size());
        return exportedDevices.get(0);
    }

    private Filter eventListenerFilter(LocalDevice device) {
        // The service implementation registers itself as listener for the events of the exporting bundle
        device.getServices()[0].getManager().getImplementation();

        assertEquals(1, eventListenerFilters.size());
        return eventListenerFilters.get(0);
    }

    private static Dictionary<String, Object> eventSource(String udn, String serviceId) {
        Dictionary<String, Object> properties = new Hashtable<>();
        properties.put(UPnPDevice.UDN, udn);
        properties.put(UPnPService.ID, serviceId);
        return properties;
    }

    @Test
    void udnPropertyWithPrefixIsUdnOfExportedDevice() {
        UDN udn = export("uuid:lamp").getIdentity().getUdn();

        // The prefix of the property is not added a second time
        assertEquals("uuid:lamp", udn.toString());
        assertEquals(UDN.valueOf("uuid:lamp"), udn);
    }

    @Test
    void udnPropertyWithoutPrefixIsIdentifierOfExportedDevice() {
        UDN udn = export("lamp").getIdentity().getUdn();

        assertEquals("uuid:lamp", udn.toString());
        assertEquals(UDN.valueOf("uuid:lamp"), udn);
    }

    @Test
    void eventListenerMatchesUdnPropertyWithPrefix() {
        Filter filter = eventListenerFilter(export("uuid:lamp"));

        assertTrue(filter.match(eventSource("uuid:lamp", SERVICE_ID)));
        assertFalse(filter.match(eventSource("uuid:other", SERVICE_ID)));
        assertFalse(filter.match(eventSource("uuid:lamp", "urn:upnp-org:serviceId:Dimming")));
    }

    @Test
    void eventListenerMatchesUdnPropertyWithoutPrefix() {
        Filter filter = eventListenerFilter(export("lamp"));

        assertTrue(filter.match(eventSource("lamp", SERVICE_ID)));
        assertFalse(filter.match(eventSource("other", SERVICE_ID)));
        assertFalse(filter.match(eventSource("lamp", "urn:upnp-org:serviceId:Dimming")));
    }
}
