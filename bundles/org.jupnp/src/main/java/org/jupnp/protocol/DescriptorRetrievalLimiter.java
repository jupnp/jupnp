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
package org.jupnp.protocol;

import java.net.URL;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

import org.jupnp.UpnpService;
import org.jupnp.UpnpServiceConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Limits how many descriptor retrievals of a {@link UpnpService} run at the same time and defers the others.
 * <p>
 * Any host on the network can announce any number of devices and can answer the descriptor requests as slowly
 * as it likes, so at most {@link #MAX_RUNNING} retrievals run concurrently. A retrieval that cannot start is not
 * lost, it waits in a queue until a running retrieval has finished. The queue is bounded
 * ({@link #MAX_PENDING} retrievals, {@link #MAX_PENDING_PER_HOST} of them for the same descriptor host) and only
 * when it is full a retrieval is dropped: the device is then discovered with one of its next announcements.
 * </p>
 * <p>
 * A descriptor location that is already running or waiting is not queued again. When a slot becomes free it is
 * given to the longest waiting retrieval of a host that has no running retrieval, if there is one, so the
 * retrievals of a single host that does not answer don't hold up everybody else for longer than necessary.
 * </p>
 * <p>
 * The next waiting retrieval is handed to {@link UpnpServiceConfiguration#getAsyncProtocolExecutor()}. Nothing
 * is reserved for it in the meantime: if the executor silently discards it, the retrieval keeps waiting and is
 * started when the next retrieval finishes or the next device is discovered. Only the last running retrieval
 * continues with the waiting ones on its own thread, as nobody is left who would start them if the executor lost
 * one. The waiting retrievals are discarded when the executor rejects them or has been shut down.
 * </p>
 * <p>
 * The state is held per {@link UpnpService} without keeping a service that is no longer used in memory.
 * </p>
 */
final class DescriptorRetrievalLimiter {

    static final int MAX_RUNNING = 4;
    static final int MAX_PENDING = 256;
    static final int MAX_PENDING_PER_HOST = 8;

    // A limiter must not refer to its service, it would never be removed from this map otherwise. The waiting
    // retrievals do refer to it, which is why they are never left behind without a running retrieval.
    private static final Map<UpnpService, DescriptorRetrievalLimiter> LIMITERS = Collections
            .synchronizedMap(new WeakHashMap<>());

    private final Logger logger = LoggerFactory.getLogger(DescriptorRetrievalLimiter.class);

    // All of them are guarded by this
    private final Set<String> running = new HashSet<>();
    private final Map<String, Integer> runningPerHost = new HashMap<>();
    private final Map<String, Retrieval> pending = new LinkedHashMap<>();
    private final Map<String, Integer> pendingPerHost = new HashMap<>();

    private DescriptorRetrievalLimiter() {
    }

    /**
     * Runs the retrieval on the calling thread if a slot is free, defers it otherwise.
     *
     * @param upnpService the service the retrieval belongs to
     * @param location the location of the descriptor
     * @param retrieval retrieves the descriptor, it is called at most once and possibly on another thread
     */
    static void execute(UpnpService upnpService, URL location, Runnable retrieval) {
        DescriptorRetrievalLimiter limiter = LIMITERS.computeIfAbsent(upnpService,
                service -> new DescriptorRetrievalLimiter());
        limiter.run(upnpService, limiter.addAndStart(location, retrieval));
    }

    /**
     * @return the number of retrievals of the service that are running
     */
    static int getRunningCount(UpnpService upnpService) {
        DescriptorRetrievalLimiter limiter = LIMITERS.get(upnpService);
        if (limiter == null) {
            return 0;
        }
        synchronized (limiter) {
            return limiter.running.size();
        }
    }

    /**
     * @return the number of retrievals of the service that are waiting for a slot
     */
    static int getPendingCount(UpnpService upnpService) {
        DescriptorRetrievalLimiter limiter = LIMITERS.get(upnpService);
        if (limiter == null) {
            return 0;
        }
        synchronized (limiter) {
            return limiter.pending.size();
        }
    }

    /**
     * Adds the retrieval and starts the next one in a single step: a retrieval that can start right away is never
     * pending for anybody else.
     *
     * @return the pending retrieval which now occupies a slot, not necessarily the added one, or <code>null</code>
     */
    private synchronized Retrieval addAndStart(URL location, Runnable retrieval) {
        add(location, retrieval);
        return start();
    }

    private void add(URL location, Runnable retrieval) {
        // Not the URL itself, comparing URLs resolves their host names
        String key = location.toExternalForm();
        if (running.contains(key) || pending.containsKey(key)) {
            logger.trace("Descriptor retrieval is already running or pending: {}", key);
            return;
        }
        String host = location.getHost() == null ? "" : location.getHost().toLowerCase(Locale.ROOT);
        if (pending.size() >= MAX_PENDING || count(pendingPerHost, host) >= MAX_PENDING_PER_HOST) {
            logger.debug("Dropping descriptor retrieval, too many are pending: {}", key);
            return;
        }
        pending.put(key, new Retrieval(key, host, retrieval));
        pendingPerHost.put(host, count(pendingPerHost, host) + 1);
    }

    /**
     * Runs the next pending retrieval on the calling thread if a slot is free.
     */
    private void runNext(UpnpService upnpService) {
        run(upnpService, start());
    }

    private void run(UpnpService upnpService, Retrieval started) {
        if (started == null) {
            return;
        }
        try {
            started.retrieval.run();
        } finally {
            finished(upnpService, started);
        }
    }

    private void finished(UpnpService upnpService, Retrieval retrieval) {
        boolean lastRunning;
        synchronized (this) {
            running.remove(retrieval.key);
            decrement(runningPerHost, retrieval.host);
            if (pending.isEmpty()) {
                return;
            }
            lastRunning = running.isEmpty();
        }
        if (lastRunning) {
            if (getExecutor(upnpService) == null) {
                discardPending();
            } else {
                // Nobody is left who would start the pending retrievals if the executor lost this one
                runNext(upnpService);
            }
        } else {
            scheduleNext(upnpService);
        }
    }

    private void scheduleNext(UpnpService upnpService) {
        Executor executor = getExecutor(upnpService);
        if (executor == null) {
            discardPending();
            return;
        }
        try {
            executor.execute(() -> runNext(upnpService));
        } catch (RejectedExecutionException e) {
            discardPending();
        }
    }

    /**
     * @return the executor for pending retrievals or <code>null</code> if the service is shutting down
     */
    private static Executor getExecutor(UpnpService upnpService) {
        UpnpServiceConfiguration configuration = upnpService.getConfiguration();
        if (configuration == null) {
            return null;
        }
        Executor executor = configuration.getAsyncProtocolExecutor();
        if (executor instanceof ExecutorService && ((ExecutorService) executor).isShutdown()) {
            return null;
        }
        return executor;
    }

    private synchronized void discardPending() {
        if (!pending.isEmpty()) {
            logger.debug("Discarding {} pending descriptor retrievals, the executor does not accept them",
                    pending.size());
        }
        pending.clear();
        pendingPerHost.clear();
    }

    /**
     * @return the pending retrieval which now occupies a slot or <code>null</code> if there is none or no slot
     */
    private synchronized Retrieval start() {
        if (running.size() >= MAX_RUNNING) {
            return null;
        }
        Retrieval next = null;
        for (Retrieval candidate : pending.values()) {
            if (next == null) {
                next = candidate;
            }
            if (!runningPerHost.containsKey(candidate.host)) {
                next = candidate;
                break;
            }
        }
        if (next == null) {
            return null;
        }
        pending.remove(next.key);
        decrement(pendingPerHost, next.host);
        running.add(next.key);
        runningPerHost.put(next.host, count(runningPerHost, next.host) + 1);
        return next;
    }

    private static int count(Map<String, Integer> counts, String host) {
        Integer count = counts.get(host);
        return count == null ? 0 : count;
    }

    private static void decrement(Map<String, Integer> counts, String host) {
        int count = count(counts, host);
        if (count > 1) {
            counts.put(host, count - 1);
        } else {
            counts.remove(host);
        }
    }

    private static final class Retrieval {

        private final String key;
        private final String host;
        private final Runnable retrieval;

        Retrieval(String key, String host, Runnable retrieval) {
            this.key = key;
            this.host = host;
            this.retrieval = retrieval;
        }
    }
}
