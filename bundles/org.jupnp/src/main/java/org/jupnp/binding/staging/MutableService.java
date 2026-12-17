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
import java.util.ArrayList;
import java.util.List;

import org.jupnp.model.Constants;
import org.jupnp.model.ValidationError;
import org.jupnp.model.ValidationException;
import org.jupnp.model.meta.Action;
import org.jupnp.model.meta.Device;
import org.jupnp.model.meta.Service;
import org.jupnp.model.meta.StateVariable;
import org.jupnp.model.types.ServiceId;
import org.jupnp.model.types.ServiceType;

/**
 * @author Christian Bauer
 */
public class MutableService {

    public ServiceType serviceType;
    public ServiceId serviceId;
    public URI descriptorURI;
    public URI controlURI;
    public URI eventSubscriptionURI;

    public List<MutableAction> actions = new ArrayList<>();
    public List<MutableStateVariable> stateVariables = new ArrayList<>();

    public Service build(Device prototype) throws ValidationException {
        validateItemCount();
        return prototype.newInstance(serviceType, serviceId, descriptorURI, controlURI, eventSubscriptionURI,
                createActions(), createStateVariables());
    }

    /**
     * The descriptor is what a remote device says about its service, the service built from it is kept in the
     * registry: refuse descriptors which declare more actions, arguments, state variables and allowed values than
     * any real service has.
     */
    private void validateItemCount() throws ValidationException {
        long items = actions.size() + (long) stateVariables.size();
        for (MutableAction action : actions) {
            items += action.arguments == null ? 0 : action.arguments.size();
        }
        for (MutableStateVariable stateVariable : stateVariables) {
            items += stateVariable.allowedValues == null ? 0 : stateVariable.allowedValues.size();
        }
        if (items > Constants.MAX_SERVICE_DESCRIPTOR_ITEMS) {
            throw new ValidationException("Validation of service failed, call getErrors() on exception",
                    List.of(new ValidationError(getClass(), "actions",
                            "Descriptor declares more than " + Constants.MAX_SERVICE_DESCRIPTOR_ITEMS
                                    + " actions, arguments, state variables and allowed values")));
        }
    }

    public Action[] createActions() {
        Action[] array = new Action[actions.size()];
        int i = 0;
        for (MutableAction action : actions) {
            array[i++] = action.build();
        }
        return array;
    }

    public StateVariable[] createStateVariables() {
        StateVariable[] array = new StateVariable[stateVariables.size()];
        int i = 0;
        for (MutableStateVariable stateVariable : stateVariables) {
            array[i++] = stateVariable.build();
        }
        return array;
    }
}
