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
import java.net.URISyntaxException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

import org.jupnp.model.ModelUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * @author Christian Bauer
 */
public class CallbackHeader extends UpnpHeader<List<URL>> {

    private static final int MAX_DISCARDED_URLS_LOGGED = 3;

    private final Logger logger = LoggerFactory.getLogger(CallbackHeader.class);

    public CallbackHeader() {
        setValue(new ArrayList<>());
    }

    public CallbackHeader(List<URL> urls) {
        this();
        getValue().addAll(urls);
    }

    public CallbackHeader(URL url) {
        this();
        getValue().add(url);
    }

    @Override
    public void setString(String s) throws InvalidHeaderException {

        if (s.isEmpty()) {
            // Well, no callback URLs are not useful but we have to consider this state
            return;
        }

        if (!s.contains("<") || !s.contains(">")) {
            throw new InvalidHeaderException("URLs not in brackets: " + s);
        }

        s = s.replaceAll("<", "");
        String[] split = s.split(">");
        try {
            List<URL> urls = new ArrayList<>();
            // The number of URLs and their content is chosen by the sender: log a few of the discarded URLs without
            // control characters and in limited length, and count the others
            int discarded = 0;
            for (String sp : split) {
                sp = sp.trim();

                // The sender chooses how many URLs this header has, so a discarded URL is only traced, like any
                // other header value we don't accept (see UpnpHeader#newInstance), and never with a stack trace
                if (!sp.startsWith("http://")) {
                    if (discarded++ < MAX_DISCARDED_URLS_LOGGED) {
                        logger.trace("Discarding non-http callback URL: {}", ModelUtil.toDiagnosticString(sp));
                    }
                    continue;
                }

                URL url = new URL(sp);
                try {
                    /*
                     * On some platforms (Android...), a valid URL might not be a valid URI, so
                     * we need to test for this and skip any invalid URI, e.g.
                     * 
                     * Java.net.URISyntaxException: Invalid % sequence: %wl in authority at index 32:
                     * http://[fe80::208:caff:fec4:824e%wlan0]:8485/eventSub
                     * at libcore.net.UriCodec.validate(UriCodec.java:58)
                     * at java.net.URI.parseURI(URI.java:394)
                     * at java.net.URI.<init>(URI.java:204)
                     * at java.net.URL.toURI(URL.java:497)
                     */
                    url.toURI();
                } catch (URISyntaxException e) {
                    if (discarded++ < MAX_DISCARDED_URLS_LOGGED) {
                        logger.trace("Discarding callback URL, not a valid URI on this platform: {} ({} at index {})",
                                ModelUtil.toDiagnosticString(url), e.getReason(), e.getIndex());
                    }
                    continue;
                }

                urls.add(url);
            }
            if (discarded > MAX_DISCARDED_URLS_LOGGED) {
                logger.trace("Discarded {} more callback URLs", discarded - MAX_DISCARDED_URLS_LOGGED);
            }
            setValue(urls);
        } catch (MalformedURLException e) {
            throw new InvalidHeaderException("Can't parse callback URLs from '" + s + "'", e);
        }
    }

    @Override
    public String getString() {
        StringBuilder s = new StringBuilder();
        for (URL url : getValue()) {
            s.append("<").append(url.toString()).append(">");
        }
        return s.toString();
    }
}
