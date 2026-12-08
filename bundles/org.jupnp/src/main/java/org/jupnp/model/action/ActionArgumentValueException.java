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
package org.jupnp.model.action;

import org.jupnp.model.types.ErrorCode;

/**
 * A decoded action input value was rejected by its state variable's allowed values or range.
 */
public class ActionArgumentValueException extends ActionException {

    public ActionArgumentValueException(String message) {
        super(ErrorCode.ARGUMENT_VALUE_OUT_OF_RANGE, message);
    }

    public ActionArgumentValueException(int errorCode, String message) {
        super(errorCode, message);
    }
}
