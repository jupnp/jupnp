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
package org.jupnp.model.gena;

import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import org.jupnp.internal.compat.java.beans.PropertyChangeEvent;
import org.jupnp.internal.compat.java.beans.PropertyChangeListener;
import org.jupnp.internal.compat.java.beans.PropertyChangeSupport;
import org.jupnp.model.ServiceManager;
import org.jupnp.model.UserConstants;
import org.jupnp.model.message.header.SubscriptionIdHeader;
import org.jupnp.model.meta.LocalService;
import org.jupnp.model.meta.StateVariable;
import org.jupnp.model.state.StateVariableValue;
import org.jupnp.model.types.UnsignedIntegerFourBytes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * An incoming subscription to a local service.
 * <p>
 * Uses the {@link org.jupnp.model.ServiceManager} to read the initial state of
 * the {@link org.jupnp.model.meta.LocalService} on instantation. Typically, the
 * {@link #registerOnService()} method is called next, and from this point forward all
 * {@link org.jupnp.model.ServiceManager#EVENTED_STATE_VARIABLES} property change
 * events are detected by this subscription. After moderation of state variable values
 * (frequency and range of changes), the {@link #eventReceived()} method is called.
 * Delivery of the event message to the subscriber is not part of this class, but the
 * implementor of {@link #eventReceived()}.
 * </p>
 *
 * @author Christian Bauer
 * @author Jochen Hiller - Changed to use Compact2 compliant Java Beans
 */
public abstract class LocalGENASubscription extends GENASubscription<LocalService> implements PropertyChangeListener {

    // The subscriber decides how long it takes to deliver the initial event and the changes queued behind it
    private static final int MAX_INITIAL_EVENT_CHANGES = 64;

    private final Logger logger = LoggerFactory.getLogger(LocalGENASubscription.class);

    final List<URL> callbackURLs;

    private PropertyChangeSupport preparedListenerSupport;
    private PropertyChangeSupport listenerSupport;
    private boolean terminated;

    // Moderation history
    final Map<String, Long> lastSentTimestamp = new HashMap<>();
    final Map<String, Long> lastSentNumericValue = new HashMap<>();

    private Deque<Collection<StateVariableValue>> initialEventChanges;

    protected LocalGENASubscription(LocalService service, List<URL> callbackURLs) throws Exception {
        super(service);
        this.callbackURLs = callbackURLs;
    }

    protected LocalGENASubscription(LocalService service, Integer requestedDurationSeconds, List<URL> callbackURLs)
            throws Exception {
        super(service);

        setSubscriptionDuration(requestedDurationSeconds);

        logger.trace("Reading initial state of local service at subscription time");
        long currentTime = System.currentTimeMillis();
        this.currentValues.clear();

        // Obtain the state and listener support under one manager lock before acknowledging the subscription.
        Collection<StateVariableValue> values = new ArrayList<>();
        getService().getManager().execute(manager -> {
            values.addAll(manager.getCurrentState());
            preparedListenerSupport = manager.getPropertyChangeSupport();
        });

        logger.trace("Got evented state variable values: {}", values.size());

        for (StateVariableValue value : values) {
            this.currentValues.put(value.getStateVariable().getName(), value);

            logger.trace("Read state variable value '{}': {}", value.getStateVariable().getName(), value);

            // Preserve "last sent" state for future moderation
            lastSentTimestamp.put(value.getStateVariable().getName(), currentTime);
            updateLastSentNumericValue(value);
        }

        this.subscriptionId = SubscriptionIdHeader.PREFIX + UUID.randomUUID();
        this.currentSequence = new UnsignedIntegerFourBytes(0);
        this.callbackURLs = callbackURLs;
    }

    public synchronized List<URL> getCallbackURLs() {
        return callbackURLs;
    }

    /**
     * Adds a property change listener on the {@link org.jupnp.model.ServiceManager}.
     */
    public void registerOnService() {
        PropertyChangeSupport support = preparedListenerSupport;
        if (support == null) {
            support = getService().getManager().getPropertyChangeSupport();
        }
        synchronized (this) {
            if (!terminated && listenerSupport == null) {
                support.addPropertyChangeListener(this);
                listenerSupport = support;
            }
        }
    }

    public synchronized void establish() {
        if (!terminated) {
            established();
        }
    }

    /**
     * Removes a property change listener on the {@link org.jupnp.model.ServiceManager}.
     */
    public void end(CancelReason reason) {
        synchronized (this) {
            if (terminated) {
                return;
            }
            terminated = true;
            if (listenerSupport != null) {
                try {
                    listenerSupport.removePropertyChangeListener(this);
                } catch (Exception e) {
                    logger.warn("Removal of local service property change listener failed", e);
                } finally {
                    listenerSupport = null;
                }
            }
        }
        ended(reason);
    }

    /**
     * Moderates {@link org.jupnp.model.ServiceManager#EVENTED_STATE_VARIABLES} events and state variable
     * values, calls {@link #eventReceived()}.
     */
    @Override
    public synchronized void propertyChange(PropertyChangeEvent e) {
        if (terminated || !e.getPropertyName().equals(ServiceManager.EVENTED_STATE_VARIABLES)) {
            return;
        }

        logger.trace("Eventing triggered, getting state for subscription: {}", getSubscriptionId());

        Collection<StateVariableValue> newValues = (Collection) e.getNewValue();
        List<StateVariableValue> changes = selectChanges(newValues);
        if (initialEventChanges != null) {
            if (changes.isEmpty()) {
                return;
            }
            if (initialEventChanges.size() >= MAX_INITIAL_EVENT_CHANGES) {
                logger.debug("Subscriber doesn't keep up with events, ending subscription: {}", this);
                clearInitialEventChanges();
                initialEventChangesExceeded();
                return;
            }
            initialEventChanges.addLast(changes);
        } else {
            setCurrentValues(changes);
            if (!changes.isEmpty()) {
                eventReceived();
            }
        }
    }

    private List<StateVariableValue> selectChanges(Collection<StateVariableValue> newValues) {
        long currentTime = System.currentTimeMillis();
        Set<String> excludedVariables = moderateStateVariables(currentTime, newValues);
        List<StateVariableValue> changes = new ArrayList<>();
        for (StateVariableValue newValue : newValues) {
            String name = newValue.getStateVariable().getName();
            if (!excludedVariables.contains(name)) {
                changes.add(newValue);
                // Apply moderation when the service changes. Time spent waiting for sequence zero
                // or previous batches must not change which deltas qualify for notification.
                lastSentTimestamp.put(name, currentTime);
                updateLastSentNumericValue(newValue);
            }
        }

        return changes;
    }

    /**
     * Remembers the number that was sent for a state variable with a minimum delta. A state variable can have no
     * value (it is sent as an empty string), in which case there is no number to compare the next value with.
     */
    private void updateLastSentNumericValue(StateVariableValue value) {
        StateVariable stateVariable = value.getStateVariable();
        if (!stateVariable.isModeratedNumericType()) {
            return;
        }
        if (value.getValue() == null) {
            lastSentNumericValue.remove(stateVariable.getName());
        } else {
            lastSentNumericValue.put(stateVariable.getName(), Long.valueOf(value.toString()));
        }
    }

    private void setCurrentValues(Collection<StateVariableValue> changes) {
        currentValues.clear();
        for (StateVariableValue value : changes) {
            currentValues.put(value.getStateVariable().getName(), value);
        }
    }

    /**
     * Checks whether a state variable is moderated, and if this change is within the maximum rate and range limits.
     *
     * @param currentTime The current unix time.
     * @param values The state variable values to moderate.
     * @return A collection of state variable values that although they might have changed, are excluded from the event.
     */
    protected synchronized Set<String> moderateStateVariables(long currentTime, Collection<StateVariableValue> values) {

        Set<String> excludedVariables = new HashSet<>();

        // Moderate event variables that have a maximum rate or minimum delta
        for (StateVariableValue stateVariableValue : values) {

            StateVariable stateVariable = stateVariableValue.getStateVariable();
            String stateVariableName = stateVariableValue.getStateVariable().getName();

            if (stateVariable.getEventDetails().getEventMaximumRateMilliseconds() == 0
                    && stateVariable.getEventDetails().getEventMinimumDelta() == 0) {
                logger.trace("Variable is not moderated: {}", stateVariable);
                continue;
            }

            // That should actually never happen, because we always "send" it as the initial state/event
            if (!lastSentTimestamp.containsKey(stateVariableName)) {
                logger.trace("Variable is moderated but was never sent before: {}", stateVariable);
                continue;
            }

            if (stateVariable.getEventDetails().getEventMaximumRateMilliseconds() > 0) {
                long timestampLastSent = lastSentTimestamp.get(stateVariableName);
                long timestampNextSend = timestampLastSent
                        + stateVariable.getEventDetails().getEventMaximumRateMilliseconds();
                if (currentTime <= timestampNextSend) {
                    logger.trace("Excluding state variable with maximum rate: {}", stateVariable);
                    excludedVariables.add(stateVariableName);
                    continue;
                }
            }

            // The minimum delta applies between two numbers, a state variable without a value is always sent
            if (stateVariable.isModeratedNumericType() && stateVariableValue.getValue() != null
                    && lastSentNumericValue.get(stateVariableName) != null) {

                long oldValue = lastSentNumericValue.get(stateVariableName);
                long newValue = Long.parseLong(stateVariableValue.toString());
                long minDelta = stateVariable.getEventDetails().getEventMinimumDelta();

                if (newValue > oldValue && newValue - oldValue < minDelta) {
                    logger.trace("Excluding state variable with minimum delta: {}", stateVariable);
                    excludedVariables.add(stateVariableName);
                    continue;
                }

                if (newValue < oldValue && oldValue - newValue < minDelta) {
                    logger.trace("Excluding state variable with minimum delta: {}", stateVariable);
                    excludedVariables.add(stateVariableName);
                }
            }

        }
        return excludedVariables;
    }

    /**
     * Listen for changes while retaining the original values until the initial notification is sent.
     */
    public void registerForInitialEvent() {
        synchronized (this) {
            if (terminated) {
                return;
            }
            initialEventChanges = new ArrayDeque<>();
        }
        registerOnService();
    }

    /**
     * Drain the batches queued behind the initial event on the same sender. Prepare each notification
     * under the subscription monitor and release it before sending.
     */
    public void finishInitialEvent(Supplier<? extends Runnable> prepareEvent) {
        try {
            Runnable event;
            while ((event = prepareNextInitialEventChange(prepareEvent)) != null) {
                event.run();
            }
        } finally {
            clearInitialEventChanges();
        }
    }

    /**
     * Called with the monitor of this subscription held when the state of the service changed too often while the
     * initial event and the changes queued behind it are delivered. Ends the subscription: skipping events would leave
     * a gap in the sequence, so the subscriber has to subscribe again.
     */
    protected void initialEventChangesExceeded() {
        end(null);
    }

    public synchronized void clearInitialEventChanges() {
        initialEventChanges = null;
    }

    private synchronized Runnable prepareNextInitialEventChange(Supplier<? extends Runnable> prepareEvent) {
        if (!terminated && initialEventChanges != null && !initialEventChanges.isEmpty()) {
            setCurrentValues(initialEventChanges.removeFirst());
            return prepareEvent.get();
        }
        initialEventChanges = null;
        return null;
    }

    public synchronized void incrementSequence() {
        this.currentSequence.increment(true);
    }

    /**
     * @param requestedDurationSeconds If <code>null</code> defaults to
     *            {@link org.jupnp.model.UserConstants#DEFAULT_SUBSCRIPTION_DURATION_SECONDS}
     */
    public synchronized void setSubscriptionDuration(Integer requestedDurationSeconds) {
        this.requestedDurationSeconds = requestedDurationSeconds == null
                ? UserConstants.DEFAULT_SUBSCRIPTION_DURATION_SECONDS
                : requestedDurationSeconds;

        setActualSubscriptionDurationSeconds(this.requestedDurationSeconds);
    }

    public abstract void ended(CancelReason reason);
}
