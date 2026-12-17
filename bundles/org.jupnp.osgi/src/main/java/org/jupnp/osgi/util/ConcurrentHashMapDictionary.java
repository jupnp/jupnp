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

import java.util.Dictionary;
import java.util.Enumeration;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A {@link Dictionary} for keys that are chosen by a remote device, such as the names of its state variables and
 * action arguments.
 * <p>
 * A {@link java.util.Hashtable} keeps keys that share a hash code in a list and compares a new key with each of them,
 * so a device that gives <i>n</i> state variables names with the same hash code makes filling a Hashtable cost
 * <i>n</i>&sup2; comparisons. A {@link ConcurrentHashMap} keeps such keys in a tree when they are {@link Comparable}.
 * Like a Hashtable it is thread-safe and accepts neither a {@code null} key nor a {@code null} value.
 * </p>
 */
public class ConcurrentHashMapDictionary<K, V> extends Dictionary<K, V> {

    private final ConcurrentHashMap<K, V> map = new ConcurrentHashMap<>();

    @Override
    public int size() {
        return map.size();
    }

    @Override
    public boolean isEmpty() {
        return map.isEmpty();
    }

    @Override
    public Enumeration<K> keys() {
        return map.keys();
    }

    @Override
    public Enumeration<V> elements() {
        return map.elements();
    }

    @Override
    public V get(Object key) {
        return map.get(key);
    }

    @Override
    public V put(K key, V value) {
        return map.put(key, value);
    }

    @Override
    public V remove(Object key) {
        return map.remove(key);
    }

    @Override
    public String toString() {
        return map.toString();
    }
}
