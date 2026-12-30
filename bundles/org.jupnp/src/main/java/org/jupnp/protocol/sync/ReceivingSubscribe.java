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
package org.jupnp.protocol.sync;

import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.ListIterator;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;

import org.jupnp.UpnpService;
import org.jupnp.internal.compat.java.beans.PropertyChangeEvent;
import org.jupnp.model.Constants;
import org.jupnp.model.gena.CancelReason;
import org.jupnp.model.gena.LocalGENASubscription;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.message.gena.IncomingSubscribeRequestMessage;
import org.jupnp.model.message.gena.OutgoingSubscribeResponseMessage;
import org.jupnp.model.meta.LocalService;
import org.jupnp.model.resource.ServiceEventSubscriptionResource;
import org.jupnp.protocol.ReceivingSync;
import org.jupnp.transport.RouterException;
import org.jupnp.util.URIUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handles reception of GENA event subscription (initial and renewal) messages.
 * <p>
 * This protocol tries to find a local event subscription URI matching the requested URI,
 * then creates a new {@link org.jupnp.model.gena.LocalGENASubscription} if no
 * subscription identifer was supplied.
 * </p>
 * <p>
 * The subscription is however only registered with the local service, and monitoring
 * of state changes is established, if the response of this protocol was successfully
 * delivered to the client which requested the subscription.
 * </p>
 * <p>
 * Once registration and monitoring is active, an initial event with the current
 * state of the service is send to the subscriber. This will only happen after the
 * subscription response message was successfully delivered to the subscriber.
 * </p>
 *
 * @author Christian Bauer
 */
public class ReceivingSubscribe extends ReceivingSync<StreamRequestMessage, OutgoingSubscribeResponseMessage> {

    // Each event tries the callback URLs in order and waits for the request timeout of every one that doesn't answer
    private static final int MAX_CALLBACK_URLS = 4;

    // Events not yet sent to a subscriber, beyond these the subscriber doesn't keep up and the subscription ends
    private static final int MAX_PENDING_EVENTS = 64;

    // A lookup blocks its thread for as long as the name server of the subscriber's choosing likes, and the threads are
    // shared with all other protocols
    private static final int MAX_CALLBACK_NAME_LOOKUPS = 4;
    private static final Semaphore CALLBACK_NAME_LOOKUPS = new Semaphore(MAX_CALLBACK_NAME_LOOKUPS);

    private final Logger logger = LoggerFactory.getLogger(ReceivingSubscribe.class);

    protected LocalGENASubscription subscription;

    // Only the request that created the subscription establishes or discards it, a renewal never does
    private boolean newSubscription;

    public ReceivingSubscribe(UpnpService upnpService, StreamRequestMessage inputMessage) {
        super(upnpService, inputMessage);
    }

    @Override
    protected OutgoingSubscribeResponseMessage executeSync() throws RouterException {

        ServiceEventSubscriptionResource resource = getUpnpService().getRegistry()
                .getResource(ServiceEventSubscriptionResource.class, getInputMessage().getUri());

        if (resource == null) {
            logger.trace("No local resource found: {}", getInputMessage());
            return null;
        }

        logger.trace("Found local event subscription matching relative request URI: {}", getInputMessage().getUri());

        IncomingSubscribeRequestMessage requestMessage = new IncomingSubscribeRequestMessage(getInputMessage(),
                resource.getModel());

        // Error conditions UDA 1.0 section 4.1.1 and 4.1.2
        if (requestMessage.getSubscriptionId() != null
                && (requestMessage.hasNotificationHeader() || requestMessage.getCallbackURLs() != null)) {
            logger.trace("Subscription ID and NT or Callback in subscribe request: {}", getInputMessage());
            return new OutgoingSubscribeResponseMessage(UpnpResponse.Status.BAD_REQUEST);
        }

        if (requestMessage.getSubscriptionId() != null) {
            return processRenewal(resource.getModel(), requestMessage);
        } else if (requestMessage.hasNotificationHeader() && requestMessage.getCallbackURLs() != null) {
            UpnpResponse.Status failure = checkCallbackURLs(requestMessage.getCallbackURLs());
            if (failure != null) {
                return new OutgoingSubscribeResponseMessage(failure);
            }
            newSubscription = true;
            return processNewSubscription(resource.getModel(), requestMessage);
        } else {
            logger.trace("No subscription ID, no NT or Callback, neither subscription or renewal: {}",
                    getInputMessage());
            return new OutgoingSubscribeResponseMessage(UpnpResponse.Status.PRECONDITION_FAILED);
        }
    }

    /**
     * Drops surplus callback URLs and replaces the hosts of the others with their addresses.
     *
     * @return The status of the response if a callback URL is not acceptable, otherwise <code>null</code>.
     */
    private UpnpResponse.Status checkCallbackURLs(List<URL> callbackURLs) {
        if (callbackURLs.size() > MAX_CALLBACK_URLS) {
            logger.debug("Ignoring all but the first {} of {} callback URLs in subscribe request: {}",
                    MAX_CALLBACK_URLS, callbackURLs.size(), getInputMessage());
            callbackURLs.subList(MAX_CALLBACK_URLS, callbackURLs.size()).clear();
        }

        /// UDA 2.0, section 4.1.1: ensure callback url is in private network range
        ListIterator<URL> callbackUrls = callbackURLs.listIterator();
        while (callbackUrls.hasNext()) {
            URL callbackUrl = callbackUrls.next();
            String host = callbackUrl.getHost();
            // Android looks up an IPv6 address like a name if it doesn't know the zone ID
            boolean isName = URIUtil.parseIPLiteral(host) == null || host.indexOf('%') >= 0;
            if (isName && !CALLBACK_NAME_LOOKUPS.tryAcquire()) {
                logger.debug("Too many host names of callback URLs are being looked up: {}", getInputMessage());
                return UpnpResponse.Status.INTERNAL_SERVER_ERROR;
            }
            try {
                InetAddress callbackAddress = getCallbackAddress(host);
                if (!(callbackAddress.isLoopbackAddress() || callbackAddress.isLinkLocalAddress()
                        || callbackAddress.isSiteLocalAddress())) {
                    logger.trace("Callback URL not on accepted address range: {}", getInputMessage());
                    return UpnpResponse.Status.PRECONDITION_FAILED;
                }
                // Deliver events to the address that was checked, not to whatever the host name resolves
                // to when an event is sent later (DNS rebinding, or a name with several addresses)
                callbackUrls.set(new URL(callbackUrl.getProtocol(), callbackAddress.getHostAddress(),
                        callbackUrl.getPort(), callbackUrl.getFile()));
            } catch (UnknownHostException | MalformedURLException e) {
                logger.trace("Unknown host for callback URL: {}", getInputMessage());
                return UpnpResponse.Status.PRECONDITION_FAILED;
            } finally {
                if (isName) {
                    CALLBACK_NAME_LOOKUPS.release();
                }
            }
        }
        return null;
    }

    /**
     * Resolves the host of a callback URL. Events are only sent to the returned address, if it is acceptable.
     * <p>
     * Called for the host of each callback URL that is used, also if it is an IP address, by the thread that processes
     * the subscribe request. Only a few names are looked up at the same time for all requests: until this method
     * returns, further subscribe requests with a name can be refused.
     * </p>
     *
     * @param host A name or an IP address, an IPv6 address is enclosed in square brackets.
     * @return The address, never <code>null</code>.
     * @throws UnknownHostException If there is no address, the subscribe request is answered with the status 412.
     */
    protected InetAddress getCallbackAddress(String host) throws UnknownHostException {
        return InetAddress.getByName(host);
    }

    protected OutgoingSubscribeResponseMessage processRenewal(LocalService service,
            IncomingSubscribeRequestMessage requestMessage) {

        subscription = getUpnpService().getRegistry().getLocalSubscription(requestMessage.getSubscriptionId());

        // Error conditions UDA 1.0 section 4.1.1 and 4.1.2
        if (subscription == null) {
            logger.trace("Invalid subscription ID for renewal request: {}", getInputMessage());
            return new OutgoingSubscribeResponseMessage(UpnpResponse.Status.PRECONDITION_FAILED);
        }

        logger.trace("Renewing subscription: {}", subscription);
        subscription.setSubscriptionDuration(getSubscriptionDurationSeconds(requestMessage));
        if (getUpnpService().getRegistry().updateLocalSubscription(subscription)) {
            return new OutgoingSubscribeResponseMessage(subscription);
        } else {
            logger.trace("Subscription went away before it could be renewed: {}", getInputMessage());
            return new OutgoingSubscribeResponseMessage(UpnpResponse.Status.PRECONDITION_FAILED);
        }
    }

    protected OutgoingSubscribeResponseMessage processNewSubscription(LocalService service,
            IncomingSubscribeRequestMessage requestMessage) {
        List<URL> callbackURLs = requestMessage.getCallbackURLs();

        // Error conditions UDA 1.0 section 4.1.1 and 4.1.2
        if (callbackURLs == null || callbackURLs.isEmpty()) {
            logger.trace("Missing or invalid Callback URLs in subscribe request: {}", getInputMessage());
            return new OutgoingSubscribeResponseMessage(UpnpResponse.Status.PRECONDITION_FAILED);
        }

        if (!requestMessage.hasNotificationHeader()) {
            logger.trace("Missing or invalid NT header in subscribe request: {}", getInputMessage());
            return new OutgoingSubscribeResponseMessage(UpnpResponse.Status.PRECONDITION_FAILED);
        }

        try {
            subscription = new EventSendingSubscription(getUpnpService(), service,
                    getSubscriptionDurationSeconds(requestMessage), callbackURLs);
        } catch (Exception e) {
            logger.warn("Couldn't create local subscription to service", e);
            return new OutgoingSubscribeResponseMessage(UpnpResponse.Status.INTERNAL_SERVER_ERROR);
        }

        int maxCount = getUpnpService().getConfiguration().getLocalSubscriptionMaxCount();
        if (!getUpnpService().getRegistry().addLocalSubscriptionIfCapacity(subscription, maxCount)) {
            if (getUpnpService().getRegistry().getResource(ServiceEventSubscriptionResource.class,
                    getInputMessage().getUri()) == null) {
                // The same response as for a request that arrives after the device was removed
                logger.trace("Local device was removed while the request was processed: {}", getInputMessage());
                subscription = null;
                return null;
            }
            logger.debug("Unable to register local subscription within the configured maximum of {}", maxCount);
            subscription = null;
            return new OutgoingSubscribeResponseMessage(UpnpResponse.Status.INTERNAL_SERVER_ERROR);
        }

        logger.trace("Returning subscription response, waiting to send initial event");
        return new OutgoingSubscribeResponseMessage(subscription);
    }

    /**
     * The subscriber only proposes a duration, it must not keep a subscription registered for an unlimited (or
     * practically unlimited) time after its last renewal.
     *
     * @return <code>null</code> for the default duration, if none was requested, if the configuration ignores
     *         requested durations, or if it is 0 (which never expires in the registry). Otherwise the requested
     *         duration, limited to {@link Constants#MAX_SUBSCRIPTION_DURATION_SECONDS}.
     */
    protected Integer getSubscriptionDurationSeconds(IncomingSubscribeRequestMessage requestMessage) {
        Integer timeoutSeconds = requestMessage.getRequestedTimeoutSeconds();
        if (timeoutSeconds == null || timeoutSeconds <= 0
                || getUpnpService().getConfiguration().isReceivedSubscriptionTimeoutIgnored()) {
            return null; // Use default value
        }
        return Math.min(timeoutSeconds, Constants.MAX_SUBSCRIPTION_DURATION_SECONDS);
    }

    /**
     * The subscription of a remote control point. This is not an inner class: the subscription stays in the registry
     * long after this protocol has completed and must not keep it, and with it the whole SUBSCRIBE request, in memory.
     */
    protected static class EventSendingSubscription extends LocalGENASubscription {

        private static final Logger logger = LoggerFactory.getLogger(ReceivingSubscribe.class);

        private final UpnpService upnpService;

        // Events in sequence order, sent one after another by a single task at a time, guarded by the monitor of
        // this subscription
        private final Deque<SendingEvent> pendingEvents = new ArrayDeque<>();
        private boolean sendingEvents;

        private volatile boolean undeliverable;

        protected EventSendingSubscription(UpnpService upnpService, LocalService service,
                Integer requestedDurationSeconds, List<URL> callbackURLs) throws Exception {
            super(service, requestedDurationSeconds, callbackURLs);
            this.upnpService = upnpService;
        }

        @Override
        public void established() {
        }

        @Override
        public void ended(CancelReason reason) {
        }

        @Override
        public void eventReceived() {
            // Called with the monitor of this subscription held, right after the current values were set: the event
            // takes them and its sequence number now and is sent after the events before it
            if (pendingEvents.size() >= MAX_PENDING_EVENTS) {
                logger.debug("Subscriber doesn't keep up with events, ending subscription: {}", this);
                endUndeliverable();
                return;
            }
            pendingEvents.addLast(upnpService.getProtocolFactory().createSendingEvent(this));
            if (!sendingEvents) {
                sendingEvents = true;
                try {
                    upnpService.getConfiguration().getEventDeliveryExecutor().execute(this::sendPendingEvents);
                } catch (RejectedExecutionException e) {
                    logger.debug("Event could not be scheduled, ending subscription: {}", this, e);
                    sendingEvents = false;
                    endUndeliverable();
                }
            }
        }

        @Override
        public void propertyChange(PropertyChangeEvent e) {
            super.propertyChange(e);
            // Not while holding the monitor of this subscription, the registry maintainer ends expired subscriptions
            // while it holds the registry lock
            if (undeliverable) {
                upnpService.getRegistry().removeLocalSubscription(this);
            }
        }

        @Override
        protected void initialEventChangesExceeded() {
            endUndeliverable();
        }

        private void endUndeliverable() {
            // Skipping events would leave a gap in the sequence, the subscriber has to subscribe again
            pendingEvents.clear();
            undeliverable = true;
            end(null);
        }

        private void sendPendingEvents() {
            SendingEvent event;
            while ((event = nextPendingEvent()) != null) {
                try {
                    event.run();
                } catch (RuntimeException e) {
                    logger.warn("Sending event failed: {}", this, e);
                }
            }
        }

        private synchronized SendingEvent nextPendingEvent() {
            SendingEvent event = pendingEvents.pollFirst();
            if (event == null) {
                sendingEvents = false;
            }
            return event;
        }
    }

    @Override
    public void responseSent(StreamResponseMessage responseMessage) {
        if (subscription == null) {
            return; // Preconditions failed very early on
        }
        if (!newSubscription) {
            // A renewal, its subscription is established already. The sequence can't tell us, it is still 0
            // until the initial event has been prepared.
            return;
        }
        if (responseMessage != null && !responseMessage.getOperation().isFailed()) {

            // Keep sequence zero and its snapshot separate from state changes while the initial event is sent.
            LocalGENASubscription pending = subscription;
            try {
                pending.registerForInitialEvent();

                // The subscription has been in the registry, with its duration running, since the request was
                // processed, and how long the delivery of the response takes is up to the subscriber. If it expired,
                // was unsubscribed or removed with its device in the meantime, whoever removed it has ended it already
                // and nobody else is going to remove the listener we have just registered. Checking after registering
                // leaves no gap: a later removal finds the listener in end().
                if (getUpnpService().getRegistry()
                        .getLocalSubscription(subscription.getSubscriptionId()) != subscription) {
                    logger.trace("Subscription was removed before its response was sent, not establishing: {}",
                            subscription);
                    subscription.end(null);
                    return;
                }

                SendingEvent initialEvent = getUpnpService().getProtocolFactory().createSendingEvent(pending);
                pending.establish();

                logger.trace("Response to subscription sent successfully, now sending initial event asynchronously");
                getUpnpService().getConfiguration().executeInitialEvent(() -> {
                    try {
                        initialEvent.run();
                    } finally {
                        pending.finishInitialEvent(
                                () -> getUpnpService().getProtocolFactory().createSendingEvent(pending));
                    }
                });
            } catch (RuntimeException | Error e) {
                // Only the task scheduled above sends the queued state changes. Not every transport reports an error
                // such as an OutOfMemoryError back to this protocol, so clean up here.
                logger.debug("Initial event could not be prepared or scheduled, removing subscription: {}", pending, e);
                getUpnpService().getRegistry().removeLocalSubscription(pending);
                try {
                    pending.end(null);
                } finally {
                    pending.clearInitialEventChanges();
                }
                if (!(e instanceof RejectedExecutionException)) {
                    throw e;
                }
            }

        } else {
            logger.trace("Subscription request's response aborted, not sending initial event");
            if (responseMessage == null) {
                logger.trace("Reason: No response at all from subscriber");
            } else {
                logger.trace("Reason: {}", responseMessage.getOperation());
            }
            logger.trace("Removing subscription from registry: {}", subscription);
            getUpnpService().getRegistry().removeLocalSubscription(subscription);
        }
    }

    @Override
    public void responseException(Throwable t) {
        if (subscription == null) {
            return; // Nothing to do, we didn't get that far
        }
        if (!newSubscription) {
            return; // A renewal, the established subscription stays until it expires or is unsubscribed
        }
        logger.trace("Response could not be send to subscriber, removing local GENA subscription: {}", subscription);
        getUpnpService().getRegistry().removeLocalSubscription(subscription);

        // This is also called when responseSent() failed, which may have registered the subscription on the service
        // already. Without the registry nobody else is going to remove that listener.
        subscription.end(null);
    }
}
