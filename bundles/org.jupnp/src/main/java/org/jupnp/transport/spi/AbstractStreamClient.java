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
package org.jupnp.transport.spi;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.jupnp.model.ModelUtil;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.util.Exceptions;
import org.jupnp.util.SpecificationViolationReporter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Implements the timeout/callback processing and unifies exception handling.
 * 
 * @author Christian Bauer
 */
public abstract class AbstractStreamClient<C extends StreamClientConfiguration, REQUEST> implements StreamClient<C> {

    private final Logger logger = LoggerFactory.getLogger(StreamClient.class);

    private static final int FAILED_REQUESTS_MAX_SIZE = 100;
    private static final int URI_MAX_LENGTH = 8000;
    // Guarded by failedRequests. Entries are ordered by most recent failure.
    private final Map<URI, Failure> failedRequests = new LinkedHashMap<>();

    @Override
    public StreamResponseMessage sendRequest(StreamRequestMessage requestMessage) throws InterruptedException {
        if (requestMessage.getUri().toString().length() > URI_MAX_LENGTH) {
            logger.warn("Ignoring HTTP request because its URI is longer than {} characters", URI_MAX_LENGTH);
            return null;
        }
        logger.trace("Preparing HTTP request: {}", requestMessage);

        String protocol = requestMessage.getUri().getScheme();

        if ("https".equalsIgnoreCase(protocol)) {
            SpecificationViolationReporter.report("HTTPS invalid.  Ignoring call " + requestMessage.getUri());
            return null;
        }

        // We want to track how long it takes
        long start = System.nanoTime();

        Failure failure = getRecentFailure(requestMessage.getUri());
        if (failure != null && failure.attempts >= getConfiguration().getRetryIterations()) {
            logger.debug("Will not attempt request because it failed {} times in the last {} seconds: {}",
                    failure.attempts, getConfiguration().getRetryAfterSeconds(), requestMessage);
            return null;
        }

        REQUEST request = createRequest(requestMessage);
        if (request == null) {
            return null;
        }

        Callable<StreamResponseMessage> callable = createCallable(requestMessage, request);
        RequestWrapper requestWrapper = new RequestWrapper(callable);

        // Execute the request on a new thread
        Future<StreamResponseMessage> future;
        try {
            future = getConfiguration().getRequestExecutorService().submit(requestWrapper);
        } catch (RejectedExecutionException e) {
            logger.debug("HTTP request executor rejected {}", requestMessage);
            try {
                abort(request);
            } finally {
                onFinally(request);
            }
            return null;
        }

        // Wait on the current thread for completion
        try {
            logger.trace("Waiting {} seconds for HTTP request to complete: {}", getConfiguration().getTimeoutSeconds(),
                    requestMessage);
            StreamResponseMessage response = future.get(getConfiguration().getTimeoutSeconds(), TimeUnit.SECONDS);

            // Log a warning if it took too long
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            logger.trace("Got HTTP response in {} ms: {}", elapsed, requestMessage);
            if (getConfiguration().getLogWarningSeconds() > 0
                    && elapsed > TimeUnit.SECONDS.toMillis(getConfiguration().getLogWarningSeconds())) {
                logger.warn("HTTP request took a long time ({} ms): {}", elapsed, requestMessage);
            }

            return response;

        } catch (InterruptedException e) {
            logger.trace("Interruption, aborting request: {}", requestMessage);
            // Cancel queued work and interrupt a running transport before aborting the request.
            future.cancel(true);
            abort(request);
            throw new InterruptedException("HTTP request interrupted and aborted");

        } catch (TimeoutException e) {

            logger.info("Timeout of {} seconds while waiting for HTTP request to complete, aborting: {}",
                    getConfiguration().getTimeoutSeconds(), requestMessage);
            // Cancel queued work and interrupt a running transport before aborting the request.
            future.cancel(true);
            abort(request);

            if (requestWrapper.started) {
                handleRequestFailure(requestMessage);
            }
            return null;

        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (!logExecutionException(cause)) {
                String message = "HTTP request failed: " + requestMessage;

                if (logger.isDebugEnabled()) {
                    // if debug then the warning will additionally contain the stacktrace of the causing exception
                    logger.warn(message, Exceptions.unwrap(cause));
                } else {
                    // compact logging
                    logger.warn("{} ({})", message, ModelUtil.toLogString(Exceptions.unwrap(cause).getMessage()));
                }
            }

            handleRequestFailure(requestMessage);
            return null;

        } catch (java.util.concurrent.CancellationException e) {
            // The request was never executed, e.g. because the overloaded executor discarded it
            logger.warn("HTTP request was not executed: {}", requestMessage);
            return null;
        } finally {
            onFinally(request);
        }
    }

    /**
     * Create a proprietary representation of this request, log warnings and
     * return <code>null</code> if creation fails.
     */
    protected abstract REQUEST createRequest(StreamRequestMessage requestMessage);

    /**
     * Create a callable procedure that will execute the request.
     */
    protected abstract Callable<StreamResponseMessage> createCallable(StreamRequestMessage requestMessage,
            REQUEST request);

    /**
     * Cancel and abort the request immediately, with the proprietary API.
     */
    protected abstract void abort(REQUEST request);

    /**
     * @return <code>true</code> if no more logging of this exception should be done.
     */
    protected abstract boolean logExecutionException(Throwable t);

    protected void onFinally(REQUEST request) {
        // Do nothing
    }

    private Failure getRecentFailure(URI uri) {
        long retryWindow = TimeUnit.SECONDS.toNanos(getConfiguration().getRetryAfterSeconds());
        if (retryWindow <= 0) {
            return null;
        }

        synchronized (failedRequests) {
            expireFailures(System.nanoTime(), retryWindow);
            return failedRequests.get(uri);
        }
    }

    private void handleRequestFailure(StreamRequestMessage requestMessage) {
        long retryWindow = TimeUnit.SECONDS.toNanos(getConfiguration().getRetryAfterSeconds());
        if (retryWindow <= 0) {
            return;
        }

        synchronized (failedRequests) {
            long now = System.nanoTime();
            expireFailures(now, retryWindow);
            URI uri = requestMessage.getUri();
            Failure previous = failedRequests.remove(uri);
            long attempts = previous == null ? 1 : previous.attempts + 1;
            failedRequests.put(uri, new Failure(now, attempts));
            if (failedRequests.size() > FAILED_REQUESTS_MAX_SIZE) {
                failedRequests.remove(failedRequests.keySet().iterator().next());
            }
        }
    }

    private void expireFailures(long now, long retryWindow) {
        var iterator = failedRequests.values().iterator();
        while (iterator.hasNext()) {
            if (now - iterator.next().time < retryWindow) {
                break;
            }
            iterator.remove();
        }
    }

    private static final class Failure {
        private final long time;
        private final long attempts;

        private Failure(long time, long attempts) {
            this.time = time;
            this.attempts = attempts;
        }
    }

    // Wrap the Callables to track if execution started or if it timed out while waiting in the executor queue
    private static final class RequestWrapper implements Callable<StreamResponseMessage> {

        private final Callable<StreamResponseMessage> task;
        private volatile boolean started;

        public RequestWrapper(Callable<StreamResponseMessage> task) {
            this.task = task;
        }

        @Override
        public StreamResponseMessage call() throws Exception {
            started = true;
            return task.call();
        }
    }
}
