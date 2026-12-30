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
package org.jupnp.support.contentdirectory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.jupnp.binding.annotations.AnnotationLocalServiceBinder;
import org.jupnp.model.DefaultServiceManager;
import org.jupnp.model.ServiceManager;
import org.jupnp.model.action.ActionInvocation;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.DeviceIdentity;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDN;
import org.jupnp.support.model.BrowseFlag;
import org.jupnp.support.model.BrowseResult;
import org.jupnp.support.model.SortCriterion;

class AbstractContentDirectoryServiceTest {

    /**
     * The application changes the content from its own thread while a control point polls the update ID, both threads
     * wait for another action to finish. The control point is first in line, it must not keep the change from being
     * evented.
     */
    @Test
    void firesSystemUpdateIDWhileActionIsExecuted() throws Exception {
        LocalService<TestContentDirectory> service = new AnnotationLocalServiceBinder()
                .read(TestContentDirectory.class);
        TestServiceManager manager = new TestServiceManager(service);
        service.setManager(manager);
        new LocalDevice(new DeviceIdentity(new UDN("server")), new UDADeviceType("MediaServer", 1),
                new DeviceDetails("Server"), service);
        List<String> events = new CopyOnWriteArrayList<>();
        manager.getPropertyChangeSupport().addPropertyChangeListener(event -> {
            if (ServiceManager.EVENTED_STATE_VARIABLES.equals(event.getPropertyName())) {
                for (Object value : (Collection<?>) event.getNewValue()) {
                    events.add(value.toString());
                }
            }
        });

        ActionInvocation<LocalService> poll = new ActionInvocation<>(service.getAction("GetSystemUpdateID"));
        Thread controlPoint = new Thread(() -> service.getExecutor(poll.getAction()).execute(poll));
        Thread application = new Thread(manager.getImplementation()::changeSystemUpdateID);
        manager.execute(m -> {
            controlPoint.start();
            manager.awaitQueued(controlPoint);
            application.start();
            manager.awaitQueued(application);
        });
        controlPoint.join(60_000);
        application.join(60_000);

        assertEquals(List.of("1"), events);
        assertEquals("1", poll.getOutput("Id").toString());
    }

    static class TestServiceManager extends DefaultServiceManager<TestContentDirectory> {

        TestServiceManager(LocalService<TestContentDirectory> service) {
            super(service, TestContentDirectory.class);
        }

        @Override
        protected TestContentDirectory createServiceInstance() {
            return new TestContentDirectory();
        }

        @Override
        protected int getLockTimeoutMillis() {
            return 30_000; // The threads must not give up on a slow machine
        }

        void awaitQueued(Thread thread) throws InterruptedException {
            for (int i = 0; i < 500 && !lock.hasQueuedThread(thread); i++) {
                Thread.sleep(10);
            }
            assertTrue(lock.hasQueuedThread(thread));
        }
    }

    static class TestContentDirectory extends AbstractContentDirectoryService {

        @Override
        public BrowseResult browse(String objectID, BrowseFlag browseFlag, String filter, long firstResult,
                long maxResults, SortCriterion[] orderby) {
            return new BrowseResult("", 0, 0);
        }
    }
}
