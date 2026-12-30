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
package org.jupnp.support.avtransport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.jupnp.binding.annotations.AnnotationLocalServiceBinder;
import org.jupnp.model.DefaultServiceManager;
import org.jupnp.model.action.ActionInvocation;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.DeviceIdentity;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;
import org.jupnp.model.types.ErrorCode;
import org.jupnp.model.types.UDADeviceType;
import org.jupnp.model.types.UDN;
import org.jupnp.support.avtransport.impl.AVTransportService;
import org.jupnp.support.avtransport.impl.AVTransportStateMachine;
import org.jupnp.support.avtransport.impl.state.AbstractState;
import org.jupnp.support.model.AVTransport;
import org.jupnp.support.model.TransportAction;
import org.jupnp.util.statemachine.States;

/**
 * The service calls its state machine through a dynamic proxy, which wraps the exceptions of the states.
 */
@SuppressWarnings({ "rawtypes", "unchecked" })
class AVTransportServiceFailureTest {

    @Test
    void messageOfStateIsReported() throws Exception {
        LocalService<AVTransportService> service = new AnnotationLocalServiceBinder().read(AVTransportService.class);
        service.setManager(new DefaultServiceManager<>(service, AVTransportService.class) {
            @Override
            protected AVTransportService createServiceInstance() {
                return new AVTransportService<>(FailingStateMachine.class, FailingState.class);
            }
        });
        new LocalDevice(new DeviceIdentity(new UDN("renderer")), new UDADeviceType("MediaRenderer", 1),
                new DeviceDetails("Renderer"), service);
        ActionInvocation<LocalService> invocation = new ActionInvocation(service.getAction("Pause"));
        invocation.setInput("InstanceID", "0");

        service.getExecutor(invocation.getAction()).execute(invocation);

        assertEquals(ErrorCode.ACTION_FAILED.getDescription() + ". No media loaded.",
                invocation.getFailure().getMessage());
        assertInstanceOf(IllegalStateException.class, invocation.getFailure().getCause());
    }

    @States(FailingState.class)
    public interface FailingStateMachine extends AVTransportStateMachine {
    }

    public static class FailingState extends AbstractState<AVTransport> {

        public FailingState(AVTransport transport) {
            super(transport);
        }

        public Class<? extends AbstractState<?>> pause() {
            throw new IllegalStateException("No media loaded", new IOException("Internal detail"));
        }

        @Override
        public TransportAction[] getCurrentTransportActions() {
            return new TransportAction[] { TransportAction.Pause };
        }
    }
}
