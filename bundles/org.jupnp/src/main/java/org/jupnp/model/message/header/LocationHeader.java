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
package org.jupnp.model.message.header;

import java.net.MalformedURLException;
import java.net.URL;

import org.jupnp.util.URIUtil;

/**
 * TODO: UDA 1.1 says it should be RfC 3986 compatible.
 *
 * <p>
 * See http://blog.jclark.com/2008/11/what-allowed-in-uri.html
 * </p>
 *
 * @author Christian Bauer
 */
public class LocationHeader extends UpnpHeader<URL> {

    public LocationHeader() {
    }

    public LocationHeader(URL value) {
        setValue(value);
    }

    public LocationHeader(String s) {
        setString(s);
    }

    @Override
    public void setString(String s) throws InvalidHeaderException {
        try {
            // Descriptors are retrieved with HTTP, the sender must not select any other URL handler
            URL url = URIUtil.toHttpURL(s);
            setValue(url);
        } catch (MalformedURLException e) {
            throw new InvalidHeaderException("Invalid URI: " + e.getMessage(), e);
        }
    }

    @Override
    public String getString() {
        return getValue().toString();
    }
}
