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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.jupnp.model.Validatable;
import org.jupnp.model.ValidationError;
import org.jupnp.model.types.Datatype;
import org.jupnp.model.types.UnsignedVariableInteger;
import org.jupnp.util.SpecificationViolationReporter;

/**
 * Type of a state variable, its default value, and integrity rules for allowed values and ranges.
 *
 * @author Christian Bauer
 * @author Jochen Hiller - use SpecificationViolationReporter
 */
public class StateVariableTypeDetails implements Validatable {

    private final Datatype datatype;
    private final String defaultValue;
    private final String[] allowedValues;
    private final StateVariableAllowedValueRange allowedValueRange;
    private final boolean enforceAllowedValues;

    public StateVariableTypeDetails(Datatype datatype) {
        this(datatype, null, null, null);
    }

    public StateVariableTypeDetails(Datatype datatype, String defaultValue) {
        this(datatype, defaultValue, null, null);
    }

    public StateVariableTypeDetails(Datatype datatype, String defaultValue, String[] allowedValues,
            StateVariableAllowedValueRange allowedValueRange) {
        this(datatype, defaultValue, allowedValues, allowedValueRange, true);
    }

    public StateVariableTypeDetails(Datatype datatype, String defaultValue, String[] allowedValues,
            StateVariableAllowedValueRange allowedValueRange, boolean enforceAllowedValues) {
        this.datatype = datatype;
        this.defaultValue = defaultValue;
        this.allowedValues = allowedValues;
        this.allowedValueRange = allowedValueRange;
        this.enforceAllowedValues = enforceAllowedValues;
    }

    public Datatype getDatatype() {
        return datatype;
    }

    public String getDefaultValue() {
        return defaultValue;
    }

    public String[] getAllowedValues() {
        // TODO: UPNP VIOLATION: DirecTV HR23/700 High Definition DVR Receiver has invalid default value
        if (!foundDefaultInAllowedValues(defaultValue, allowedValues)) {
            List<String> list = new ArrayList<>(Arrays.asList(allowedValues));
            list.add(getDefaultValue());
            return list.toArray(new String[list.size()]);
        }
        return allowedValues;
    }

    public StateVariableAllowedValueRange getAllowedValueRange() {
        return allowedValueRange;
    }

    /**
     * Whether to enforce the allowed values or range on incoming SOAP arguments.
     */
    public boolean shouldEnforceAllowedValues() {
        return enforceAllowedValues;
    }

    /**
     * Checks a value against the allowed value list or the allowed value range, if any.
     * <p>
     * For a range, this check enforces the minimum and maximum. It does not check alignment to the step.
     * </p>
     *
     * @param value The value to check, as converted by the {@link Datatype} of this state variable.
     * @return <code>true</code> if the value is allowed or if there is no restriction to check.
     */
    public boolean isAllowedValue(Object value) {
        String[] allowed = getAllowedValues();
        if (allowed != null) {
            // StringDatatype represents an empty string as null.
            return Arrays.asList(allowed).contains(value == null ? "" : value.toString());
        }

        if (getAllowedValueRange() != null) {
            double number;
            if (value instanceof UnsignedVariableInteger) {
                number = ((UnsignedVariableInteger) value).getValue();
            } else if (value instanceof Number) {
                number = ((Number) value).doubleValue();
            } else {
                return true;
            }
            return number >= getAllowedValueRange().getMinimum() && number <= getAllowedValueRange().getMaximum();
        }

        return true;
    }

    protected boolean foundDefaultInAllowedValues(String defaultValue, String[] allowedValues) {
        if (defaultValue == null || allowedValues == null) {
            return true;
        }
        for (String s : allowedValues) {
            if (s.equals(defaultValue)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public List<ValidationError> validate() {
        List<ValidationError> errors = new ArrayList<>();

        if (getDatatype() == null) {
            errors.add(new ValidationError(getClass(), "datatype", "Service state variable has no datatype"));
        }

        if (getAllowedValues() != null) {

            if (getAllowedValueRange() != null) {
                errors.add(new ValidationError(getClass(), "allowedValues",
                        "Allowed value list of state variable can not also be restricted with allowed value range"));
            }

            if (getDatatype() != null && !Datatype.Builtin.STRING.equals(getDatatype().getBuiltin())) {
                errors.add(new ValidationError(getClass(), "allowedValues",
                        "Allowed value list of state variable only available for string datatype, not: "
                                + getDatatype()));
            }

            for (String s : getAllowedValues()) {
                if (s.length() > 31) {
                    SpecificationViolationReporter.report("Allowed value string must be less than 32 chars: {}", s);
                }
            }

            if (!foundDefaultInAllowedValues(defaultValue, allowedValues)) {
                SpecificationViolationReporter.report("Allowed string values don't contain default value: {}",
                        defaultValue);
            }
        }

        if (getAllowedValueRange() != null) {
            errors.addAll(getAllowedValueRange().validate());
        }

        return errors;
    }
}
