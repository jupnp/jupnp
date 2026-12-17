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

import org.jupnp.model.ModelUtil;
import org.jupnp.util.SpecificationViolationReporter;

/**
 * Reports the specification violations found by the validation of the state variables, actions and action arguments
 * of a service.
 * <p>
 * The number of these items is chosen by the service descriptor, which is remote input. While a service is validated,
 * only the first few violations are reported, the others are counted so that {@link Service#validate()} can report
 * their number in a single message. Validation happens on the calling thread, hence the count is kept per thread.
 * The violations of an item that is validated on its own, outside of the validation of a service, are all reported.
 * </p>
 */
final class ValidationReports {

    private static final int MAX_REPORTS_PER_SERVICE = 3;

    private static final ThreadLocal<int[]> SERVICE_REPORTS = new ThreadLocal<>();

    private ValidationReports() {
    }

    /**
     * @return <code>true</code> if the caller started the validation of a service and has to call
     *         {@link #endService()}, <code>false</code> if a validation is already in progress on this thread.
     */
    static boolean beginService() {
        if (SERVICE_REPORTS.get() != null) {
            return false;
        }
        SERVICE_REPORTS.set(new int[1]);
        return true;
    }

    /**
     * @return The number of violations that have not been reported since {@link #beginService()}.
     */
    static int endService() {
        int[] reports = SERVICE_REPORTS.get();
        SERVICE_REPORTS.remove();
        return reports == null ? 0 : Math.max(0, reports[0] - MAX_REPORTS_PER_SERVICE);
    }

    /**
     * Reports a violation unless the limit of the service in validation is reached.
     *
     * @param arguments The arguments of the message, they are text of the descriptor and therefore reported in limited
     *            length and without control characters.
     */
    static void report(Device device, String format, Object... arguments) {
        int[] reports = SERVICE_REPORTS.get();
        if (reports != null && reports[0]++ >= MAX_REPORTS_PER_SERVICE) {
            return;
        }
        Object[] diagnosticArguments = new Object[arguments.length];
        for (int i = 0; i < arguments.length; i++) {
            diagnosticArguments[i] = ModelUtil.toDiagnosticString(arguments[i]);
        }
        SpecificationViolationReporter.report(device, format, diagnosticArguments);
    }
}
