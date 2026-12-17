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
package org.jupnp.util;

import java.io.UnsupportedEncodingException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.regex.Pattern;

/**
 * @author Christian Bauer
 */
public class URIUtil {

    /**
     * Four decimal numbers from 0 to 255 without leading zeros, the <code>IPv4address</code> of RFC 3986.
     */
    private static final Pattern IPV4_LITERAL = Pattern
            .compile("(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}");

    /**
     * Hexadecimal groups of an IPv6 address on one side of <code>::</code>, or nothing.
     */
    private static final Pattern IPV6_GROUPS = Pattern.compile("([0-9a-fA-F]{1,4}(:[0-9a-fA-F]{1,4})*)?");

    /**
     * Guarantees that the returned URI is absolute, no matter what the argument is.
     *
     * @param base An absolute base URI, can be null!
     * @param uri A string that either represents a relative or an already absolute URI
     * @return An absolute URI
     * @throws IllegalArgumentException If the base URI is null and the given URI string is not absolute
     */
    public static URI createAbsoluteURI(URI base, String uri) throws IllegalArgumentException {
        return createAbsoluteURI(base, URI.create(uri));
    }

    public static URI createAbsoluteURI(URI base, URI relativeOrNot) throws IllegalArgumentException {
        if (base == null && !relativeOrNot.isAbsolute()) {
            throw new IllegalArgumentException("Base URI is null and given URI is not absolute");
        } else if (base == null && relativeOrNot.isAbsolute()) {
            return relativeOrNot;
        } else {
            assert base != null;
            // If the given base URI has no path we give it a root path
            if (base.getPath().isEmpty()) {
                try {
                    base = new URI(base.getScheme(), base.getAuthority(), "/", base.getQuery(), base.getFragment());
                } catch (Exception e) {
                    throw new IllegalArgumentException(e);
                }
            }
            return base.resolve(relativeOrNot);
        }
    }

    public static URL createAbsoluteURL(URL base, String uri) throws IllegalArgumentException {
        return createAbsoluteURL(base, URI.create(uri));
    }

    public static URL createAbsoluteURL(URL base, URI relativeOrNot) throws IllegalArgumentException {

        if (base == null && !relativeOrNot.isAbsolute()) {
            throw new IllegalArgumentException("Base URL is null and given URI is not absolute");
        } else if (base == null && relativeOrNot.isAbsolute()) {
            try {
                return toHttpURL(relativeOrNot);
            } catch (Exception e) {
                throw new IllegalArgumentException("Base URL was null and given URI can't be converted to URL");
            }
        } else {
            try {
                assert base != null;
                URI baseURI = base.toURI();
                URI absoluteURI = createAbsoluteURI(baseURI, relativeOrNot);
                return toHttpURL(absoluteURI);
            } catch (Exception e) {
                throw new IllegalArgumentException("Base URL is not an URI, or can't create absolute URI (null?), "
                        + "or absolute URI can not be converted to URL", e);
            }
        }
    }

    public static URL createAbsoluteURL(URI base, URI relativeOrNot) throws IllegalArgumentException {
        try {
            return toHttpURL(createAbsoluteURI(base, relativeOrNot));
        } catch (Exception e) {
            throw new IllegalArgumentException("Absolute URI can not be converted to URL", e);
        }
    }

    public static URL createAbsoluteURL(InetAddress address, int localStreamPort, URI relativeOrNot)
            throws IllegalArgumentException {
        try {
            if (address instanceof Inet6Address) {
                return createAbsoluteURL(new URL("http://[" + address.getHostAddress() + "]:" + localStreamPort),
                        relativeOrNot);
            } else if (address instanceof Inet4Address) {
                return createAbsoluteURL(new URL("http://" + address.getHostAddress() + ":" + localStreamPort),
                        relativeOrNot);
            } else {
                throw new IllegalArgumentException("InetAddress is neither IPv4 nor IPv6: " + address);
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("Address, port, and URI can not be converted to URL", e);
        }
    }

    public static URI createRelativePathURI(URI uri) {
        assertRelativeURI("Given", uri);

        // Remove all "./" segments
        URI normalizedURI = uri.normalize();

        // Remove all "../" segments
        String uriString = normalizedURI.toString();
        int idx;
        while ((idx = uriString.indexOf("../")) != -1) {
            uriString = uriString.substring(0, idx) + uriString.substring(idx + 3);
        }

        // Make relative path
        while (uriString.startsWith("/")) {
            uriString = uriString.substring(1);
        }

        return URI.create(uriString);
    }

    public static URI createRelativeURI(URI base, URI full) {
        return base.relativize(full);
    }

    public static URI createRelativeURI(URL base, URL full) throws IllegalArgumentException {
        try {
            return createRelativeURI(base.toURI(), full.toURI());
        } catch (Exception e) {
            throw new IllegalArgumentException("Can't convert base or full URL to URI", e);
        }
    }

    public static URI createRelativeURI(URI base, URL full) throws IllegalArgumentException {
        try {
            return createRelativeURI(base, full.toURI());
        } catch (Exception e) {
            throw new IllegalArgumentException("Can't convert full URL to URI", e);
        }
    }

    public static URI createRelativeURI(URL base, URI full) throws IllegalArgumentException {
        try {
            return createRelativeURI(base.toURI(), full);
        } catch (Exception e) {
            throw new IllegalArgumentException("Can't convert base URL to URI", e);
        }
    }

    public static boolean isAbsoluteURI(String s) {
        URI uri = URI.create(s);
        return uri.isAbsolute();
    }

    public static void assertRelativeURI(String what, URI uri) {
        if (uri.isAbsolute()) {
            throw new IllegalArgumentException(what + " URI must be relative, without scheme and authority");
        }
    }

    public static URL toURL(URI uri) {
        if (uri == null) {
            return null;
        }
        try {
            return uri.toURL();
        } catch (MalformedURLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Converts the URI of a UPnP resource (descriptor, control, eventing, icon) into a URL. Such a URI is usually
     * text that a remote peer has sent and UPnP resources are retrieved with HTTP, so any other scheme is rejected
     * <em>before</em> <code>java.net.URL</code> looks up its handler. That lookup would accept <code>file:</code>,
     * <code>jar:</code> or <code>ftp:</code>, and it asks the JVM-wide {@link java.net.URLStreamHandlerFactory} for
     * every scheme it doesn't know. In an OSGi framework this is a query of the service registry, which the
     * framework might keep for every scheme it was asked for.
     *
     * @param uri An absolute URI
     * @return The URL, its protocol is HTTP (or HTTPS)
     * @throws MalformedURLException If the URI has another scheme or can't be converted
     * @throws IllegalArgumentException If the URI is not absolute
     */
    public static URL toHttpURL(URI uri) throws MalformedURLException {
        if (uri.isAbsolute() && !isHttpScheme(uri.getScheme())) {
            throw new MalformedURLException("not an HTTP URL, unsupported protocol: " + uri.getScheme());
        }
        return uri.toURL();
    }

    /**
     * Same as {@link #toHttpURL(URI)}, for text that is not necessarily a valid URI (<code>LOCATION</code> header,
     * <code>URLBase</code> element).
     *
     * @throws MalformedURLException If the string is not an HTTP (or HTTPS) URL
     */
    public static URL toHttpURL(String url) throws MalformedURLException {
        // java.net.URL ignores surrounding whitespace
        String s = url.trim();
        int schemeEnd = s.indexOf(':');
        if (schemeEnd == -1 || !isHttpScheme(s.substring(0, schemeEnd))) {
            throw new MalformedURLException("not an HTTP URL: " + url);
        }
        return new URL(s);
    }

    private static boolean isHttpScheme(String scheme) {
        return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
    }

    public static URI toURI(URL url) {
        if (url == null) {
            return null;
        }
        try {
            return url.toURI();
        } catch (URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Parses the host of a URL or of an HTTP <code>Host</code> header if it is an IP literal, without any name
     * resolution.
     * <p>
     * An IP literal is an IPv4 address in dotted-quad notation, four decimal numbers from 0 to 255 without leading
     * zeros, or an IPv6 address enclosed in brackets, optionally followed by a zone ID such as <code>%25eth0</code>.
     * Anything else is not an IP literal: a host name, but also the other IPv4 notations
     * {@link InetAddress#getByName(String)} accepts, such as <code>127.1</code>, which platforms interpret
     * differently.
     * </p>
     * <p>
     * The zone ID is not part of the returned address, a caller comparing addresses has to decide how to treat it.
     * </p>
     *
     * @param host The host, for example <code>192.168.1.10</code> or <code>[fe80::1]</code>.
     * @return The address, or <code>null</code> if the host is <code>null</code> or not an IP literal.
     */
    public static InetAddress parseIPLiteral(String host) {
        if (host == null) {
            return null;
        }
        byte[] address;
        if (host.length() > 2 && host.startsWith("[") && host.endsWith("]")) {
            String literal = host.substring(1, host.length() - 1);
            int zone = literal.indexOf('%');
            if (zone >= 0) {
                if (zone == literal.length() - 1 || literal.indexOf(']') >= 0) {
                    return null;
                }
                literal = literal.substring(0, zone);
            }
            address = parseIPv6Literal(literal);
        } else {
            address = parseIPv4Literal(host);
        }
        if (address == null) {
            return null;
        }
        try {
            return InetAddress.getByAddress(address);
        } catch (UnknownHostException e) {
            // Only thrown for an address of illegal length
            return null;
        }
    }

    private static byte[] parseIPv4Literal(String literal) {
        if (!IPV4_LITERAL.matcher(literal).matches()) {
            return null;
        }
        String[] numbers = literal.split("\\.");
        byte[] address = new byte[4];
        for (int i = 0; i < address.length; i++) {
            address[i] = (byte) Integer.parseInt(numbers[i]);
        }
        return address;
    }

    private static byte[] parseIPv6Literal(String literal) {
        String groups = literal;
        byte[] ipv4Address = null;
        int lastColon = literal.lastIndexOf(':');
        if (lastColon >= 0 && literal.indexOf('.', lastColon) >= 0) {
            // The last 32 bits written as an IPv4 address: parse two groups of zeros instead, then copy it over them
            ipv4Address = parseIPv4Literal(literal.substring(lastColon + 1));
            if (ipv4Address == null) {
                return null;
            }
            groups = literal.substring(0, lastColon + 1) + "0:0";
        }

        // At most one "::", which stands for one or more groups of zeros
        String[] parts = groups.split("::", -1);
        if (parts.length > 2) {
            return null;
        }
        for (String part : parts) {
            if (!IPV6_GROUPS.matcher(part).matches()) {
                return null;
            }
        }
        String[] head = parts[0].isEmpty() ? new String[0] : parts[0].split(":");
        String[] tail = parts.length < 2 || parts[1].isEmpty() ? new String[0] : parts[1].split(":");
        if (parts.length == 2 ? head.length + tail.length > 7 : head.length != 8) {
            return null;
        }

        byte[] address = new byte[16];
        for (int i = 0; i < head.length; i++) {
            setIPv6Group(address, i, head[i]);
        }
        for (int i = 0; i < tail.length; i++) {
            setIPv6Group(address, 8 - tail.length + i, tail[i]);
        }
        if (ipv4Address != null) {
            System.arraycopy(ipv4Address, 0, address, 12, 4);
        }
        return address;
    }

    private static void setIPv6Group(byte[] address, int index, String group) {
        int value = Integer.parseInt(group, 16);
        address[2 * index] = (byte) (value >> 8);
        address[2 * index + 1] = (byte) value;
    }

    public static String percentEncode(String s) {
        try {
            // The overload with a Charset requires Android 13 (API level 33)
            return s == null ? "" : URLEncoder.encode(s, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 is always supported", e);
        }
    }

    public static String percentDecode(String s) {
        try {
            // The overload with a Charset requires Android 13 (API level 33)
            return s == null ? "" : URLDecoder.decode(s, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 is always supported", e);
        }
    }

    /**
     * Implementation of path/query/fragment encoding as explained here:
     * http://www.lunatech-research.com/archives/2009/02/03/what-every-web-developer-must-know-about-url-encoding
     */

    public static final BitSet ALLOWED = new BitSet() {
        {
            int i;
            for (i = 'a'; i <= 'z'; i++) {
                set(i);
            }
            for (i = 'A'; i <= 'Z'; i++) {
                set(i);
            }
            for (i = '0'; i <= '9'; i++) {
                set(i);
            }
            set('!');
            set('$');
            set('&');
            set('\'');
            set('(');
            set(')');
            set('*');
            set('+');
            set(',');
            set(';');
            set('=');
            set('-');
            set('.');
            set('_');
            set('~');
            set(':');
            set('@');
        }
    };

    public static final BitSet PATH_SEGMENT = new BitSet() {
        {
            or(ALLOWED);
            clear(';');
        }
    };

    public static final BitSet PATH_PARAM_NAME = new BitSet() {
        {
            or(ALLOWED);
            clear(';');
            clear('=');
        }
    };

    public static final BitSet PATH_PARAM_VALUE = new BitSet() {
        {
            or(ALLOWED);
            clear(';');
        }
    };

    public static final BitSet QUERY = new BitSet() {
        {
            or(ALLOWED);
            set('/');
            set('?');
            clear('=');
            clear('&');
            clear('+');
        }
    };

    public static final BitSet FRAGMENT = new BitSet() {
        {
            or(ALLOWED);
            set('/');
            set('?');
        }
    };

    public static String encodePathSegment(final String pathSegment) {
        return encode(PATH_SEGMENT, pathSegment, "UTF-8");
    }

    public static String encodePathParamName(final String pathParamName) {
        return encode(PATH_PARAM_NAME, pathParamName, "UTF-8");
    }

    public static String encodePathParamValue(final String pathParamValue) {
        return encode(PATH_PARAM_VALUE, pathParamValue, "UTF-8");
    }

    public static String encodeQueryNameOrValue(final String queryNameOrValue) {
        return encode(QUERY, queryNameOrValue, "UTF-8");
    }

    public static String encodeFragment(final String fragment) {
        return encode(FRAGMENT, fragment, "UTF-8");
    }

    public static String encode(BitSet allowedCharacters, String s, String charset) {
        if (s == null) {
            return null;
        }
        final StringBuilder encoded = new StringBuilder(s.length() * 3);
        final char[] characters = s.toCharArray();
        try {
            for (char c : characters) {
                if (allowedCharacters.get(c)) {
                    encoded.append(c);
                } else {
                    byte[] bytes = String.valueOf(c).getBytes(charset);
                    for (byte b : bytes) {
                        encoded.append(String.format("%%%1$02X", b & 0xFF));
                    }
                }
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return encoded.toString();
    }
}
