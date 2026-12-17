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

import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.TimeZone;

import org.jupnp.model.types.Datatype;
import org.jupnp.model.types.Datatype.Builtin;
import org.jupnp.model.types.UnsignedVariableInteger;
import org.osgi.service.upnp.UPnPLocalStateVariable;

/**
 * @author Bruce Green
 */
public class OSGiDataConverter {

    // Only the patterns are shared: SimpleDateFormat is not thread-safe, and values are converted concurrently on the
    // threads that handle action and event requests, so a formatter is created for each conversion.
    private static final String DATE_FORMAT = "yyyy-MM-dd";
    private static final String DATETIME_FORMAT = "yyyy-MM-dd'T'HH:mm:ss";
    private static final String DATETIME_TZ_FORMAT = "yyyy-MM-dd'T'HH:mm:ssZ";
    private static final String TIME_FORMAT = "HH:mm:ss";
    private static final String TIME_TZ_FORMAT = "HH:mm:ssZ";

    /*
     * Integer ui1, ui2, i1, i2, i4, int
     * Long ui4, time, time.tz
     * Float r4, float
     * Double r8, number, fixed.14.4
     * Character char
     * String string, uri, uuid
     * Date date, dateTime, dateTime.tz
     * Boolean boolean
     * byte[] bin.base64, bin.hex
     */

    private static boolean isInteger(Builtin builtin) {
        return builtin.equals(Builtin.UI1) || builtin.equals(Builtin.UI2) || builtin.equals(Builtin.I1)
                || builtin.equals(Builtin.I2) || builtin.equals(Builtin.I4) || builtin.equals(Builtin.INT);
    }

    private static boolean isLong(Builtin builtin) {
        return builtin.equals(Builtin.UI4) || builtin.equals(Builtin.TIME) || builtin.equals(Builtin.TIME_TZ);
    }

    private static boolean isFloat(Builtin builtin) {
        return builtin.equals(Builtin.R4) || builtin.equals(Builtin.FLOAT);
    }

    private static boolean isDouble(Builtin builtin) {
        return builtin.equals(Builtin.R8) || builtin.equals(Builtin.NUMBER) || builtin.equals(Builtin.FIXED144);
    }

    private static boolean isCharacter(Builtin builtin) {
        return builtin.equals(Builtin.CHAR);
    }

    private static boolean isString(Builtin builtin) {
        return builtin.equals(Builtin.STRING) || builtin.equals(Builtin.URI) || builtin.equals(Builtin.UUID);
    }

    private static boolean isDate(Builtin builtin) {
        return builtin.equals(Builtin.DATE) || builtin.equals(Builtin.DATETIME) || builtin.equals(Builtin.DATETIME_TZ);
    }

    private static boolean isBoolean(Builtin builtin) {
        return builtin.equals(Builtin.BOOLEAN);
    }

    private static boolean isByte(Builtin builtin) {
        return builtin.equals(Builtin.BIN_HEX) || builtin.equals(Builtin.BIN_BASE64);
    }

    public static Object toOSGiValue(Datatype type, Object input) {
        Object output = null;

        if (type.getBuiltin() == null) {
            // A vendor-defined datatype, there is no OSGi type for it
            return null;
        }

        if (isInteger(type.getBuiltin())) {
            output = toInteger(input);
        } else if (isLong(type.getBuiltin())) {
            output = toLong(input);
        } else if (isFloat(type.getBuiltin())) {
            output = toFloat(input);
        } else if (isDouble(type.getBuiltin())) {
            output = toDouble(input);
        } else if (isCharacter(type.getBuiltin())) {
            output = toCharacter(input);
        } else if (isString(type.getBuiltin())) {
            output = toString(input);
        } else if (isDate(type.getBuiltin())) {
            output = toDate(input);
        } else if (isBoolean(type.getBuiltin())) {
            output = toBoolean(input);
        } else if (isByte(type.getBuiltin())) {
            output = toByte(input);
        }

        return output;
    }

    /*
     * Integer ui1, ui2, i1, i2, i4, int
     */
    private static Integer toInteger(Object input) {
        Integer output = null;

        if (input instanceof Integer) {
            output = (Integer) input;
        } else if (input instanceof UnsignedVariableInteger) {
            output = ((UnsignedVariableInteger) input).getValue().intValue();
        }

        return output;
    }

    static long toMilliseconds(int hours, int mins, int secs) {
        return (secs + (mins * 60) + (hours * (60 * 60))) * 1000;
    }

    /*
     * Long ui4, time, time.tz
     */
    private static Long toLong(Object input) {
        Long output = null;

        if (input instanceof Long) {
            output = (Long) input;
        } else if (input instanceof UnsignedVariableInteger) {
            output = ((UnsignedVariableInteger) input).getValue();
        } else if (input instanceof Calendar) {
            Calendar calendar = (Calendar) input;
            output = toMilliseconds(calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE),
                    calendar.get(Calendar.SECOND));

        }

        return output;
    }

    /*
     * Float r4, float
     */
    private static Float toFloat(Object input) {
        Float output = null;

        if (input instanceof Float) {
            output = (Float) input;
        } else if (input instanceof Double) {
            output = ((Double) input).floatValue();
        }

        return output;
    }

    /*
     * Double r8, number, fixed.14.4
     */
    private static Double toDouble(Object input) {
        Double output = null;

        if (input instanceof Double) {
            output = (Double) input;
        }

        return output;
    }

    /*
     * Character char
     */
    private static Character toCharacter(Object input) {
        Character output = null;

        if (input instanceof Character) {
            output = (Character) input;
        }

        return output;
    }

    /*
     * String string, uri, uuid
     */
    private static String toString(Object input) {
        String output = null;

        if (input == null) {
            output = "";
        } else if (input instanceof String) {
            output = (String) input;
        } else if (input instanceof URI) {
            output = String.valueOf(input.toString());
        }

        return output;
    }

    /*
     * Date date, dateTime, dateTime.tz
     */
    private static Date toDate(Object input) {
        Date output = null;

        if (input instanceof Date) {
            output = (Date) input;
        } else if (input instanceof Calendar) {
            output = new Date(((Calendar) input).getTimeInMillis());
        }

        return output;
    }

    /*
     * Boolean boolean
     */
    private static Boolean toBoolean(Object input) {
        Boolean output = null;

        if (input instanceof Boolean) {
            output = (Boolean) input;
        }

        return output;
    }

    /*
     * byte[] bin.base64, bin.hex
     *
     * Base64Datatype and BinHexDatatype hold the decoded value as byte[], which is the OSGi type as well.
     */
    private static byte[] toByte(Object input) {
        byte[] output = null;

        if (input == null) {
            output = new byte[0];
        } else if (input instanceof byte[]) {
            output = ((byte[]) input).clone();
        }

        return output;
    }

    public static Object tojUPnPValue(String type, Object value) {
        if (value instanceof Date) {
            Date date = (Date) value;

            if (type.equals(UPnPLocalStateVariable.TYPE_DATE)) {
                value = new SimpleDateFormat(DATE_FORMAT).format(date);
            } else if (type.equals(UPnPLocalStateVariable.TYPE_DATETIME)) {
                value = new SimpleDateFormat(DATETIME_FORMAT).format(date);
            } else if (type.equals(UPnPLocalStateVariable.TYPE_DATETIME_TZ)) {
                value = new SimpleDateFormat(DATETIME_TZ_FORMAT).format(date);
            }
        } else if (value instanceof Long) {

            if (type.equals(UPnPLocalStateVariable.TYPE_TIME)) {
                int offset = TimeZone.getDefault().getOffset((Long) value);
                Date date = new Date((Long) value - offset);
                value = new SimpleDateFormat(TIME_FORMAT).format(date);
            } else if (type.equals(UPnPLocalStateVariable.TYPE_TIME_TZ)) {
                int offset = TimeZone.getDefault().getOffset((Long) value);
                Date date = new Date((Long) value - offset);
                value = new SimpleDateFormat(TIME_TZ_FORMAT).format(date);
            } else {
                value = value.toString();
            }
        } else if (!(value instanceof byte[])) {
            // A byte[] (bin.base64, bin.hex) is kept: Base64Datatype and BinHexDatatype take the decoded value as
            // byte[] and encode it when it is written
            value = value.toString();
        }

        return value;
    }
}
