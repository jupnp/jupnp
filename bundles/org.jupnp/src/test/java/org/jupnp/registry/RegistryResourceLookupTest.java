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

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.jupnp.data.SampleData;
import org.jupnp.mock.MockUpnpService;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.resource.DeviceDescriptorResource;
import org.jupnp.model.resource.IconResource;
import org.jupnp.model.resource.Resource;
import org.jupnp.model.resource.ServiceControlResource;
import org.jupnp.model.resource.ServiceDescriptorResource;
import org.jupnp.model.resource.ServiceEventCallbackResource;
import org.jupnp.model.resource.ServiceEventSubscriptionResource;

class RegistryResourceLookupTest {

    static final int RESOURCES = 20000;
    static final int LOOKUPS = 100000;

    @Test
    void lookupDoesNotVisitAllResources() throws Exception {
        // A remote device registers one resource per service, the number of resources is controlled by the network.
        // Resources of jUPnP's own classes are found by their path, a lookup does not ask every registered resource
        // whether it matches. These classes cannot count how often they are asked, so this limits the time instead:
        // if every lookup asked all of them, these lookups would take more than a minute instead of milliseconds.
        LocalDevice localDevice = SampleData.createLocalDevice();
        LocalService localService = localDevice.getServices()[0];
        RemoteService remoteService = SampleData.createRemoteDevice().getServices()[0];
        List<Function<URI, Resource<?>>> resourceClasses = List.of(path -> new Resource<>(path, "foo"),
                path -> new DeviceDescriptorResource(path, localDevice),
                path -> new IconResource(path, localDevice.getIcons()[0]),
                path -> new ServiceControlResource(path, localService),
                path -> new ServiceDescriptorResource(path, localService),
                path -> new ServiceEventSubscriptionResource(path, localService),
                path -> new ServiceEventCallbackResource(path, remoteService));

        for (Function<URI, Resource<?>> resourceClass : resourceClasses) {
            Registry registry = new RegistryImpl();
            for (int i = 0; i < RESOURCES; i++) {
                registry.addResource(resourceClass.apply(URI.create("/dev/foo/svc/bar-" + i + "/event/cb")));
            }
            assertEquals(RESOURCES, registry.getResources().size());

            URI registered = URI.create("/dev/foo/svc/bar-" + (RESOURCES - 1) + "/event/cb");
            Resource<?> resource = registry.getResource(registered);
            assertNotNull(resource);
            assertNull(registry.getResource(URI.create("/dev/foo/svc/baz/event/cb/")));

            URI missing = URI.create("/dev/foo/svc/baz/event/cb");
            assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
                for (int i = 0; i < LOOKUPS; i++) {
                    assertNull(registry.getResource(missing));
                    assertSame(resource, registry.getResource(registered));
                }
            }, resource.toString());
        }
    }

    @Test
    void lookupByPathAndQuery() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();

        Resource<String> resource = new Resource<>(URI.create("/this/is/a/test?with=query"), "foo");
        registry.addResource(resource);

        assertSame(resource, registry.getResource(URI.create("/this/is/a/test?with=query")));
        assertSame(resource, registry.getResource(Resource.class, URI.create("/this/is/a/test?with=query")));
        assertNull(registry.getResource(URI.create("/this/is/a/test")));
        assertNull(registry.getResource(URI.create("/this/is/a/test?with=another")));
        assertThrows(IllegalArgumentException.class,
                () -> registry.getResource(URI.create("http://host/this/is/a/test?with=query")));

        upnpService.shutdown();
    }

    @Test
    void lookupWithTrailingSlash() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();

        Resource<String> resource = new Resource<>(URI.create("/this/is/a/test"), "foo");
        registry.addResource(resource);

        assertSame(resource, registry.getResource(URI.create("/this/is/a/test")));
        assertSame(resource, registry.getResource(URI.create("/this/is/a/test/")));
        assertNull(registry.getResource(URI.create("/this/is/a/test//")));

        upnpService.shutdown();
    }

    @Test
    void addReplacesAndRemoveUnregisters() throws Exception {
        MockUpnpService upnpService = new MockUpnpService();
        upnpService.startup();
        Registry registry = upnpService.getRegistry();

        Resource<String> resource = new Resource<>(URI.create("/this/is/a/test"), "foo");
        Resource<String> replacement = new Resource<>(URI.create("/this/is/a/test"), "bar");

        registry.addResource(resource);
        registry.addResource(replacement);
        assertEquals(1, registry.getResources().size());
        assertSame(replacement, registry.getResource(URI.create("/this/is/a/test")));

        assertTrue(registry.removeResource(resource));
        assertFalse(registry.removeResource(resource));
        assertEquals(0, registry.getResources().size());
        assertNull(registry.getResource(URI.create("/this/is/a/test")));

        upnpService.shutdown();
    }

    @Test
    void explicitlyRegisteredCustomMatcherCanResolveAliases() {
        Registry registry = new RegistryImpl();
        URI path = URI.create("/resource");
        URI alias = URI.create("/alias");
        Resource<String> custom = new Resource<>(path, "custom") {
            @Override
            public boolean matches(URI requestedPath) {
                return alias.equals(requestedPath);
            }
        };
        registry.addResource(custom);
        assertSame(custom, registry.getResource(alias));
        assertNull(registry.getResource(path));

        Resource<String> replacement = new Resource<>(path, "replacement");
        registry.addResource(replacement);
        assertSame(replacement, registry.getResource(path));
        assertNull(registry.getResource(alias));
    }

    @Test
    void subclassWhichOverridesMatchingIsAskedForOtherPaths() {
        Registry registry = new RegistryImpl();
        RemoteService service = SampleData.createRemoteDevice().getServices()[0];

        // Also a subclass of one of jUPnP's own resource classes, which are otherwise only found by their path
        Resource<RemoteService> prefixResource = new ServiceEventCallbackResource(URI.create("/prefix"), service) {
            @Override
            public boolean matches(URI pathQuery) {
                String path = getPathQuery().getPath();
                return pathQuery.getPath().equals(path) || pathQuery.getPath().startsWith(path + "/");
            }
        };
        registry.addResource(prefixResource);

        assertSame(prefixResource, registry.getResource(URI.create("/prefix/some/path")));
        assertSame(prefixResource, registry.getResource(ServiceEventCallbackResource.class, URI.create("/prefix/a")));
        assertSame(prefixResource, registry.getResource(URI.create("/prefix")));
        assertNull(registry.getResource(URI.create("/prefixed")));
        assertNull(registry.getResource(URI.create("/other/path")));

        assertTrue(registry.removeResource(prefixResource));
        assertNull(registry.getResource(URI.create("/prefix/some/path")));
    }

    @Test
    void subclassWhichDoesNotOverrideMatchingIsFoundByItsPath() {
        Registry registry = new RegistryImpl();
        RemoteService service = SampleData.createRemoteDevice().getServices()[0];

        Resource<String> resource = new Resource<>(URI.create("/this/is/a/test"), "foo") {
        };
        Resource<RemoteService> callbackResource = new ServiceEventCallbackResource(URI.create("/this/is/a/callback"),
                service) {
        };
        registry.addResource(resource);
        registry.addResource(callbackResource);

        assertSame(resource, registry.getResource(URI.create("/this/is/a/test")));
        assertSame(resource, registry.getResource(URI.create("/this/is/a/test/")));
        assertSame(callbackResource, registry.getResource(URI.create("/this/is/a/callback")));
        assertNull(registry.getResource(URI.create("/this/is/a")));
        assertNull(registry.getResource(URI.create("/this/is/a/test/other")));

        assertTrue(registry.removeResource(resource));
        assertNull(registry.getResource(URI.create("/this/is/a/test")));
        assertSame(callbackResource, registry.getResource(URI.create("/this/is/a/callback")));
    }
}
