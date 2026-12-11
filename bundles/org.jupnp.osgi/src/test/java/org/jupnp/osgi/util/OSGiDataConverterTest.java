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
package org.jupnp.osgi.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.osgi.service.upnp.UPnPStateVariable;

class OSGiDataConverterTest {

    private static final int CONVERSIONS_PER_THREAD = 100_000;

    @Test
    void convertsDatesOnTwoThreadsAtTheSameTime() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier start = new CyclicBarrier(2);
            Future<Integer> wrongOnOneThread = pool.submit(countWrongConversions(start, new Date(1_600_000_000_000L)));
            Future<Integer> wrongOnTheOther = pool.submit(countWrongConversions(start, new Date(1_700_000_000_000L)));

            assertEquals(0, wrongOnOneThread.get() + wrongOnTheOther.get());
        } finally {
            pool.shutdownNow();
        }
    }

    private static Callable<Integer> countWrongConversions(CyclicBarrier start, Date date) {
        String expected = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss").format(date);
        return () -> {
            start.await();
            int wrong = 0;
            for (int i = 0; i < CONVERSIONS_PER_THREAD; i++) {
                if (!expected.equals(OSGiDataConverter.tojUPnPValue(UPnPStateVariable.TYPE_DATETIME, date))) {
                    wrong++;
                }
            }
            return wrong;
        };
    }
}
