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
package org.jupnp.registry;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.jupnp.model.ModelUtil;
import org.jupnp.model.meta.Device;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Serializes one listener's callbacks per device and reconciles registry membership if the queue fills. */
class ListenerNotifications<D extends Device<?, ?, ?>> {

    static final int MAX_PENDING = 1000;
    static final int MAX_TOTAL_PENDING = 4096;

    private enum Change {
        ADDED,
        UPDATED,
        REMOVED
    }

    private static final class Notification<D> {
        final Change change;
        final D device;
        final D replaced;

        Notification(Change change, D device, D replaced) {
            this.change = change;
            this.device = device;
            this.replaced = replaced;
        }
    }

    private static final class Pending<D> {
        final Deque<Notification<D>> queue = new ArrayDeque<>();
        boolean delivering;
    }

    private static final class ListenerState<D> {
        final RegistryListener listener;
        final Map<String, Pending<D>> pending = new LinkedHashMap<>();
        final Map<String, D> deliveredDevices = new HashMap<>();
        int queued;
        int delivering;
        boolean needsSync;
        boolean syncing;
        volatile boolean forgotten;

        ListenerState(RegistryListener listener) {
            this.listener = listener;
        }
    }

    private final Logger logger = LoggerFactory.getLogger(Registry.class);
    private final Predicate<RegistryListener> registeredListener;
    private final Supplier<Collection<D>> registeredDevices;
    private final BiConsumer<RegistryListener, D> added;
    private final BiConsumer<RegistryListener, D> updated;
    private final BiConsumer<RegistryListener, D> removed;

    // Also guards the queues and state of each listener. Registry snapshots and callbacks are taken outside it.
    private final Map<RegistryListener, ListenerState<D>> listeners = new IdentityHashMap<>();
    private int queued;

    ListenerNotifications(Predicate<RegistryListener> registeredListener, Supplier<Collection<D>> registeredDevices,
            BiConsumer<RegistryListener, D> added, BiConsumer<RegistryListener, D> updated,
            BiConsumer<RegistryListener, D> removed) {
        this.registeredListener = registeredListener;
        this.registeredDevices = registeredDevices;
        this.added = added;
        this.updated = updated;
        this.removed = removed;
    }

    void added(Executor executor, RegistryListener listener, D device, D replaced) {
        enqueue(executor, listener, new Notification<>(Change.ADDED, device, replaced));
    }

    void updated(Executor executor, RegistryListener listener, D device) {
        enqueue(executor, listener, new Notification<>(Change.UPDATED, device, null));
    }

    void removed(Executor executor, RegistryListener listener, D device) {
        enqueue(executor, listener, new Notification<>(Change.REMOVED, device, null));
    }

    void forget(RegistryListener listener) {
        synchronized (listeners) {
            ListenerState<D> state = listeners.remove(listener);
            if (state != null) {
                state.forgotten = true;
                discardQueued(state);
            }
        }
    }

    private void enqueue(Executor executor, RegistryListener listener, Notification<D> notification) {
        synchronized (listeners) {
            ListenerState<D> state = listeners.get(listener);
            if (state == null) {
                // The listener can have been removed after the caller looked up the listeners to notify
                if (!registeredListener.test(listener)) {
                    return;
                }
                state = new ListenerState<>(listener);
                listeners.put(listener, state);
            }
            if (state.syncing) {
                state.needsSync = true;
                return;
            }
            if (!state.needsSync) {
                Pending<D> pending = state.pending.computeIfAbsent(identifier(notification.device),
                        ignored -> new Pending<>());
                Notification<D> last = pending.queue.peekLast();
                if (notification.change == Change.UPDATED && last != null && last.change == Change.UPDATED) {
                    return;
                }
                ListenerState<D> saturated = null;
                if (pending.queue.size() >= MAX_PENDING) {
                    saturated = state;
                } else if (queued >= MAX_TOTAL_PENDING) {
                    // Make room at the listener with the largest backlog, which is not necessarily this one
                    saturated = state;
                    for (ListenerState<D> candidate : listeners.values()) {
                        if (candidate.queued > saturated.queued) {
                            saturated = candidate;
                        }
                    }
                }
                if (saturated != null) {
                    discardQueued(saturated);
                    saturated.needsSync = true;
                }
                if (saturated != state) {
                    pending.queue.addLast(notification);
                    state.queued++;
                    queued++;
                }
            }
        }
        executor.execute(this::drain);
    }

    private void discardQueued(ListenerState<D> state) {
        for (Pending<D> pending : state.pending.values()) {
            queued -= pending.queue.size();
            pending.queue.clear();
        }
        state.pending.clear();
        state.queued = 0;
    }

    private void drain() {
        Runnable task;
        while ((task = next()) != null) {
            task.run();
        }
    }

    private Runnable next() {
        synchronized (listeners) {
            for (ListenerState<D> state : listeners.values()) {
                if (state.syncing) {
                    continue;
                }
                if (state.needsSync) {
                    if (state.delivering == 0) {
                        state.needsSync = false;
                        state.syncing = true;
                        return () -> reconcile(state);
                    }
                    continue;
                }
                for (Map.Entry<String, Pending<D>> entry : state.pending.entrySet()) {
                    Pending<D> pending = entry.getValue();
                    if (!pending.delivering && !pending.queue.isEmpty()) {
                        String key = entry.getKey();
                        Notification<D> notification = pending.queue.removeFirst();
                        pending.delivering = true;
                        state.delivering++;
                        state.queued--;
                        queued--;
                        return () -> deliver(state, key, pending, notification);
                    }
                }
            }
            return null;
        }
    }

    private void deliver(ListenerState<D> state, String key, Pending<D> pending, Notification<D> notification) {
        D device = notification.device;
        try {
            switch (notification.change) {
                case ADDED:
                    if (notification.replaced != null) {
                        notifyListener(state, removed, notification.replaced);
                    }
                    notifyListener(state, added, device);
                    break;
                case UPDATED:
                    notifyListener(state, updated, device);
                    break;
                case REMOVED:
                    notifyListener(state, removed, device);
                    break;
            }
        } finally {
            synchronized (listeners) {
                if (notification.change == Change.ADDED) {
                    state.deliveredDevices.put(key, device);
                } else if (notification.change == Change.REMOVED) {
                    state.deliveredDevices.remove(key);
                }
                pending.delivering = false;
                state.delivering--;
                if (pending.queue.isEmpty()) {
                    state.pending.remove(key);
                }
            }
        }
    }

    private void reconcile(ListenerState<D> state) {
        // Every queued callback for this listener was discarded and its in-flight callbacks finished.
        // A concurrent registry change requests a fresh snapshot after this one has been delivered.
        try {
            Map<String, D> registered = new HashMap<>();
            for (D device : registeredDevices.get()) {
                registered.put(identifier(device), device);
            }
            state.deliveredDevices.forEach((key, device) -> {
                if (registered.get(key) != device) {
                    notifyListener(state, removed, device);
                }
            });
            registered.forEach((key, device) -> {
                if (state.deliveredDevices.get(key) != device) {
                    notifyListener(state, added, device);
                }
            });
            state.deliveredDevices.clear();
            state.deliveredDevices.putAll(registered);
        } finally {
            synchronized (listeners) {
                state.syncing = false;
            }
        }
    }

    private void notifyListener(ListenerState<D> state, BiConsumer<RegistryListener, D> callback, D device) {
        if (state.forgotten) {
            return;
        }
        try {
            callback.accept(state.listener, device);
        } catch (RuntimeException e) {
            logger.warn("Registry listener {} failed on notification about {}", state.listener.getClass().getName(),
                    ModelUtil.toLogString(device.getIdentity().getUdn()), e);
        }
    }

    private static String identifier(Device<?, ?, ?> device) {
        return device.getIdentity().getUdn().getIdentifierString();
    }
}
