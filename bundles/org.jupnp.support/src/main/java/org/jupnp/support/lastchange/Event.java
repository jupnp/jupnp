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
package org.jupnp.support.lastchange;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;
import java.util.function.Predicate;

import org.jupnp.model.types.UnsignedIntegerFourBytes;

/**
 * @author Christian Bauer
 * @author Amit Kumar Mondal - Code Refactoring
 */
public class Event {

    protected List<InstanceID> instanceIDs = new IndexedInstances();

    public Event() {
    }

    public Event(List<InstanceID> instanceIDs) {
        this.instanceIDs = instanceIDs;
    }

    /**
     * @return The instances of this event. An instance that was read from a received <em>LastChange</em> document
     *         returns a copy of its ID, see {@link InstanceID#getId()}.
     */
    public List<InstanceID> getInstanceIDs() {
        return instanceIDs;
    }

    public InstanceID getInstanceID(UnsignedIntegerFourBytes id) {
        for (InstanceID instance : candidates(id)) {
            if (instance.getId().equals(id)) {
                return instance;
            }
        }
        return null;
    }

    private List<InstanceID> candidates(UnsignedIntegerFourBytes id) {
        List<InstanceID> list = getInstanceIDs();
        if (list instanceof IndexedInstances) {
            Map<Long, List<InstanceID>> byId = ((IndexedInstances) list).index();
            if (byId != null) {
                return id == null ? Collections.emptyList() : byId.getOrDefault(id.getValue(), Collections.emptyList());
            }
        }

        // A caller-supplied list or instance can change outside this Event's control.
        return list;
    }

    public void clear() {
        instanceIDs = new IndexedInstances();
    }

    public void setEventedValue(UnsignedIntegerFourBytes id, EventedValue<?> ev) {
        InstanceID instanceID = null;
        for (InstanceID i : getInstanceIDs()) {
            if (i.getId().equals(id)) {
                instanceID = i;
            }
        }
        if (instanceID == null) {
            instanceID = new InstanceID(id);
            getInstanceIDs().add(instanceID);
        }

        instanceID.getValues().removeIf(existingEv -> existingEv.getClass().equals(ev.getClass()));
        instanceID.getValues().add(ev);
    }

    public <EV extends EventedValue<?>> EV getEventedValue(UnsignedIntegerFourBytes id, Class<EV> type) {
        for (InstanceID instanceID : candidates(id)) {
            if (!instanceID.getId().equals(id)) {
                continue;
            }
            for (EventedValue<?> eventedValue : instanceID.getValues()) {
                if (eventedValue.getClass().equals(type)) {
                    return (EV) eventedValue;
                }
            }
        }
        return null;
    }

    public boolean hasChanges() {
        for (InstanceID instanceID : instanceIDs) {
            if (!instanceID.getValues().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * An incoming instance ID is a value from the document. Return a copy because the numeric wrapper is mutable.
     */
    static final class ParsedInstance extends InstanceID {
        private final long parsedId;

        ParsedInstance(UnsignedIntegerFourBytes id) {
            super(id);
            parsedId = id.getValue();
        }

        @Override
        public UnsignedIntegerFourBytes getId() {
            return new UnsignedIntegerFourBytes(parsedId);
        }
    }

    private static final class IndexedInstances extends AbstractList<InstanceID> implements RandomAccess {
        private final List<InstanceID> values = new ArrayList<>();
        private Map<Long, List<InstanceID>> byId;
        private boolean indexed;

        @Override
        public InstanceID get(int index) {
            return values.get(index);
        }

        @Override
        public int size() {
            return values.size();
        }

        @Override
        public void add(int index, InstanceID instance) {
            values.add(index, instance);
            modCount++;
            invalidateIndex();
        }

        @Override
        public InstanceID set(int index, InstanceID instance) {
            InstanceID previous = values.set(index, instance);
            invalidateIndex();
            return previous;
        }

        @Override
        public InstanceID remove(int index) {
            InstanceID previous = values.remove(index);
            modCount++;
            invalidateIndex();
            return previous;
        }

        // AbstractList changes several elements one by one, which moves the rest of the backing list every time.
        // Change them at once like the list that was used here before, and rebuild the index only once.

        @Override
        protected void removeRange(int fromIndex, int toIndex) {
            values.subList(fromIndex, toIndex).clear();
            modCount++;
            invalidateIndex();
        }

        @Override
        public boolean addAll(int index, Collection<? extends InstanceID> instances) {
            return changed(values.addAll(index, instances));
        }

        @Override
        public boolean removeAll(Collection<?> instances) {
            return changed(values.removeAll(instances));
        }

        @Override
        public boolean retainAll(Collection<?> instances) {
            return changed(values.retainAll(instances));
        }

        @Override
        public boolean removeIf(Predicate<? super InstanceID> filter) {
            return changed(values.removeIf(filter));
        }

        private boolean changed(boolean changed) {
            if (changed) {
                modCount++;
                invalidateIndex();
            }
            return changed;
        }

        private void invalidateIndex() {
            byId = null;
            indexed = false;
        }

        Map<Long, List<InstanceID>> index() {
            if (!indexed) {
                byId = buildIndex();
                indexed = true;
            }
            return byId;
        }

        private Map<Long, List<InstanceID>> buildIndex() {
            Map<Long, List<InstanceID>> result = new HashMap<>();
            for (InstanceID instance : values) {
                if (!(instance instanceof ParsedInstance)) {
                    return null;
                }
                result.computeIfAbsent(((ParsedInstance) instance).parsedId, key -> new ArrayList<>(1)).add(instance);
            }
            return result;
        }
    }
}
