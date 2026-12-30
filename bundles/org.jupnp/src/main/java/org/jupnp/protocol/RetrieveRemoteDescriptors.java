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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import org.jupnp.UpnpService;
import org.jupnp.UpnpServiceConfiguration;
import org.jupnp.binding.xml.DescriptorBindingException;
import org.jupnp.binding.xml.DeviceDescriptorBinder;
import org.jupnp.binding.xml.ServiceDescriptorBinder;
import org.jupnp.model.Constants;
import org.jupnp.model.ModelUtil;
import org.jupnp.model.ValidationError;
import org.jupnp.model.ValidationException;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.StreamResponseMessage;
import org.jupnp.model.message.UpnpHeaders;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.meta.Action;
import org.jupnp.model.meta.Icon;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.meta.StateVariable;
import org.jupnp.model.types.ServiceId;
import org.jupnp.model.types.ServiceType;
import org.jupnp.model.types.UDN;
import org.jupnp.registry.RegistrationException;
import org.jupnp.transport.Router;
import org.jupnp.transport.RouterException;
import org.jupnp.util.Exceptions;
import org.jupnp.util.URIUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Retrieves all remote device XML descriptors, parses them, creates an immutable device and service metadata graph.
 * <p>
 * This implementation encapsulates all steps which are necessary to create a fully usable and populated
 * device metadata graph of a particular UPnP device. It starts with an unhydrated and typically just
 * discovered {@link org.jupnp.model.meta.RemoteDevice}, the only property that has to be available is
 * its {@link org.jupnp.model.meta.RemoteDeviceIdentity}.
 * </p>
 * <p>
 * This protocol implementation will then retrieve the device's XML descriptor, parse it, and retrieve and
 * parse all service descriptors until all device and service metadata has been retrieved. The fully
 * hydrated device is then added to the {@link org.jupnp.registry.Registry}.
 * </p>
 * <p>
 * Any descriptor retrieval, parsing, or validation error of the metadata will abort this protocol
 * with a warning message in the log.
 * </p>
 *
 * @author Christian Bauer
 * @author Kai Kreuzer - fixed service and embedded device processing
 */
public class RetrieveRemoteDescriptors implements Runnable {

    private final Logger logger = LoggerFactory.getLogger(RetrieveRemoteDescriptors.class);

    private final UpnpService upnpService;
    private RemoteDevice rd;

    // Service descriptor requests of a pass that may fail or go unanswered
    private static final int MAX_REQUESTS_PER_PASS = 32;
    private static final long SERVICE_BUDGET = TimeUnit.SECONDS.toNanos(10);
    private static final int SERVICE_BUDGET_REQUEST_TIMEOUTS = 3;
    private static final long RETRY_DELAY = TimeUnit.SECONDS.toNanos(30);

    private static final ConcurrentHashMap<String, Boolean> activeRetrievals = new ConcurrentHashMap<>();
    // The size of the descriptor of each described service, so that a service which a later pass takes over from the
    // registered device still counts for the limits of its device graph
    private static final Map<RemoteService, Long> serviceDescriptorSizes = Collections
            .synchronizedMap(new WeakHashMap<>());
    private RemoteDevice registeredDevice;
    private RemoteDevice.DescriptorRetry retry;
    protected List<UDN> errorsAlreadyLogged = new ArrayList<>();

    // The actions, arguments, state variables and allowed values of the services of the device graph described so far
    private long describedServiceItems;
    // The size of the descriptors of the device graph retrieved, or taken over from the registered device, so far
    private long retrievedDescriptorSize;

    public RetrieveRemoteDescriptors(UpnpService upnpService, RemoteDevice rd) {
        this.upnpService = upnpService;
        this.rd = rd;
    }

    public UpnpService getUpnpService() {
        return upnpService;
    }

    @Override
    public void run() {

        URL deviceURL = rd.getIdentity().getDescriptorURL();
        if (deviceURL == null) {
            return;
        }
        String host = deviceURL.getHost();
        if (URIUtil.parseIPLiteral(host) == null || host.indexOf('%') >= 0) {
            // The services of such a device are not usable, see RemoteDevice#normalizeServiceURI(URI), and looking up
            // the name can block a thread of the HTTP client for a long time. Android also looks up an IPv6 address
            // with an unknown zone ID.
            logger.debug("Not retrieving descriptor, location of the device is not an IP address: {}", rd);
            return;
        }
        // The number of concurrent retrievals is limited, this retrieval is deferred if it can't start now
        DescriptorRetrievalLimiter.execute(upnpService, deviceURL, () -> retrieve(deviceURL));
    }

    private void retrieve(URL deviceURL) {
        String location = deviceURL.toExternalForm();
        // Check again after admission. This also covers tasks that waited for a slot or in the protocol executor.
        if (activeRetrievals.putIfAbsent(location, Boolean.TRUE) != null) {
            return;
        }
        try {
            UDN udn = rd.getIdentity().getUdn();
            registeredDevice = getUpnpService().getRegistry().getRemoteDevice(udn, true);
            if (registeredDevice == null) {
                // A registered graph that embeds a device with this UDN is this device only if it was described from
                // this location. A graph of another location must not keep this device from being described.
                RemoteDevice embedded = getUpnpService().getRegistry().getRemoteDevice(udn, false);
                RemoteDevice root = embedded == null ? null : embedded.getRoot();
                URL rootLocation = root == null ? null : root.getIdentity().getDescriptorURL();
                if (rootLocation != null && location.equals(rootLocation.toExternalForm())) {
                    registeredDevice = root;
                }
            }
            retry = registeredDevice == null ? null : registeredDevice.getDescriptorRetry();
            if (registeredDevice != null) {
                long now = nanoTime();
                URL registeredLocation = registeredDevice.getIdentity().getDescriptorURL();
                if (retry == null || !retry.isDue(now) || registeredLocation == null
                        || !location.equals(registeredLocation.toExternalForm())) {
                    return;
                }
                // Throttle even when the next device descriptor request itself fails.
                registeredDevice.setDescriptorRetry(new RemoteDevice.DescriptorRetry(now + RETRY_DELAY,
                        retry.nextServiceIndex, retry.describedServices));
            }
            describe();
        } catch (RouterException | RuntimeException | StackOverflowError | OutOfMemoryError e) {
            // The remote device chooses what is retrieved and parsed. An unchecked exception must not leave this task
            // either, it ends the thread of the executor, and on Android the application with it.
            logger.warn("Descriptor retrieval failed: {}: {}", ModelUtil.toLogString(deviceURL),
                    ModelUtil.toLogString(Exceptions.unwrap(e)));
            logger.debug("Descriptor retrieval failed", e);
        } finally {
            activeRetrievals.remove(location);
        }
    }

    protected long nanoTime() {
        return System.nanoTime();
    }

    protected void describe() throws RouterException {

        // All of the following is a very expensive and time consuming procedure, thanks to the
        // braindead design of UPnP. Several GET requests, several descriptors, several XML parsing
        // steps - all of this could be done with one and it wouldn't make a difference. So every
        // call of this method has to be really necessary and rare.

        if (getUpnpService().getRouter() == null) {
            logger.warn("Router not yet initialized");
            return;
        }

        StreamRequestMessage deviceDescRetrievalMsg;
        StreamResponseMessage deviceDescMsg;

        try {

            deviceDescRetrievalMsg = new StreamRequestMessage(UpnpRequest.Method.GET,
                    rd.getIdentity().getDescriptorURL());

            // Extra headers
            UpnpServiceConfiguration config = getUpnpService().getConfiguration();
            if (config != null) {
                UpnpHeaders headers = config.getDescriptorRetrievalHeaders(rd.getIdentity());
                if (headers != null) {
                    deviceDescRetrievalMsg.getHeaders().putAll(headers);
                }
            } else {
                logger.debug("Configuration not available, skipping descriptor retrieval headers");
            }

            logger.debug("Sending device descriptor retrieval message: {}", deviceDescRetrievalMsg);
            deviceDescMsg = getUpnpService().getRouter().send(deviceDescRetrievalMsg);

        } catch (IllegalArgumentException e) {
            // UpnpRequest constructor can throw IllegalArgumentException on invalid URI
            // IllegalArgumentException can also be thrown by Apache HttpClient on blank URI in send()
            logger.warn("Device descriptor retrieval failed: {}, possibly invalid URL: {}",
                    ModelUtil.toLogString(rd.getIdentity().getDescriptorURL()), ModelUtil.toLogString(e));
            logger.debug("Device descriptor retrieval failed", e);
            return;
        }

        if (deviceDescMsg == null) {
            logger.warn("Device descriptor retrieval failed, no response: {}",
                    ModelUtil.toLogString(rd.getIdentity().getDescriptorURL()));
            return;
        }

        if (deviceDescMsg.getOperation().isFailed()) {
            logger.warn("Device descriptor retrieval failed: {}, {}",
                    ModelUtil.toLogString(rd.getIdentity().getDescriptorURL()),
                    ModelUtil.toLogString(deviceDescMsg.getOperation().getResponseDetails()));
            return;
        }

        if (!deviceDescMsg.isContentTypeTextUDA()) {
            logger.debug("Received device descriptor without or with invalid Content-Type: {}",
                    rd.getIdentity().getDescriptorURL());
            // We continue despite the invalid UPnP message because we can still hope to convert the content
        }

        String descriptorContent = deviceDescMsg.getBodyString();
        if (descriptorContent == null || descriptorContent.isEmpty()) {
            logger.warn("Received empty device descriptor: {}",
                    ModelUtil.toLogString(rd.getIdentity().getDescriptorURL()));
            return;
        }

        logger.debug("Received root device descriptor: {}", deviceDescMsg);
        describe(descriptorContent);
    }

    protected void describe(String descriptorXML) throws RouterException {

        boolean notifiedStart = false;
        RemoteDevice describedDevice = null;
        try {

            UpnpServiceConfiguration config = getUpnpService().getConfiguration();
            if (config == null) {
                logger.warn("Configuration not available, cannot parse device descriptor: {}",
                        ModelUtil.toLogString(rd.getIdentity().getDescriptorURL()));
                return;
            }

            // The limits of the device graph count from this descriptor on
            describedServiceItems = 0;
            retrievedDescriptorSize = 0;
            countDescriptorSize(descriptorXML);

            DeviceDescriptorBinder deviceDescriptorBinder = config.getDeviceDescriptorBinderUDA10();

            describedDevice = deviceDescriptorBinder.describe(rd, descriptorXML);

            logger.debug("Remote device described (without services) notifying listeners: {}", describedDevice);
            notifiedStart = registeredDevice == null
                    && getUpnpService().getRegistry().notifyDiscoveryStart(describedDevice);

            logger.debug("Hydrating described device's services: {}", describedDevice);
            RemoteDevice hydratedDevice = describeServices(describedDevice);
            RemoteDevice.DescriptorRetry progress = hydratedDevice == null ? null : hydratedDevice.getDescriptorRetry();
            if (hydratedDevice == null || (progress != null && progress.describedServices == 0)) {
                if (notifiedStart) {
                    getUpnpService().getRegistry().notifyDiscoveryFailure(describedDevice,
                            new DescriptorBindingException("Device service description failed: " + rd));
                    // Keep the described device visible even if all service requests failed. It keeps nothing of
                    // its service descriptors, only the size of its device descriptor counts.
                    describedDevice.setDescriptorRetry(progress);
                    getUpnpService().getRegistry().addDevice(describedDevice, descriptorXML.length());
                } else if (registeredDevice != null && progress != null && retry != null) {
                    registeredDevice.setDescriptorRetry(new RemoteDevice.DescriptorRetry(progress.nextAttemptNanos,
                            progress.nextServiceIndex, retry.describedServices));
                }
            } else {
                getUpnpService().getRegistry().addDevice(hydratedDevice, retrievedDescriptorSize);
            }
        } catch (ValidationException e) {
            // Avoid error log spam each time device is discovered, errors are logged once per device.
            if (!errorsAlreadyLogged.contains(rd.getIdentity().getUdn())) {
                errorsAlreadyLogged.add(rd.getIdentity().getUdn());
                logger.warn("Could not validate device model: {}", ModelUtil.toLogString(rd));
                for (ValidationError validationError : e.getErrors()) {
                    logger.warn("{}", ModelUtil.toLogString(validationError));
                }
                if (describedDevice != null && notifiedStart) {
                    getUpnpService().getRegistry().notifyDiscoveryFailure(describedDevice, e);
                }
            }

        } catch (DescriptorBindingException e) {
            // The exception and its causes quote the descriptor in their messages: warn with the root cause on a single
            // line
            logger.warn("Could not hydrate device or its services from descriptor: {}: {}", ModelUtil.toLogString(rd),
                    ModelUtil.toLogString(Exceptions.unwrap(e)));
            logger.debug("Could not hydrate device or its services from descriptor", e);
            if (describedDevice != null && notifiedStart) {
                getUpnpService().getRegistry().notifyDiscoveryFailure(describedDevice, e);
            }

        } catch (RegistrationException e) {
            logger.warn("Adding hydrated device to registry failed: {}: {}", ModelUtil.toLogString(rd),
                    ModelUtil.toLogString(e));
            logger.debug("Adding hydrated device to registry failed", e);
            if (describedDevice != null && notifiedStart) {
                getUpnpService().getRegistry().notifyDiscoveryFailure(describedDevice, e);
            }

        } catch (RuntimeException e) {
            logger.warn("Processing the descriptors of the device failed: {}: {}",
                    ModelUtil.toLogString(rd.getIdentity().getDescriptorURL()),
                    ModelUtil.toLogString(Exceptions.unwrap(e)));
            logger.debug("Processing the descriptors of the device failed", e);
            if (describedDevice != null && notifiedStart) {
                getUpnpService().getRegistry().notifyDiscoveryFailure(describedDevice, e);
            }

        } catch (StackOverflowError | OutOfMemoryError e) {
            // The remote device chooses the size and the structure of its descriptors, and a DOM parser can call
            // itself for every nested element, as the one of Android does. Without the stack trace, which is
            // as deep as the descriptor.
            logger.warn("Processing the descriptors of the device failed: {}: {}",
                    ModelUtil.toDiagnosticString(rd.getIdentity().getDescriptorURL()), e.toString());
            if (describedDevice != null && notifiedStart) {
                getUpnpService().getRegistry().notifyDiscoveryFailure(describedDevice,
                        new DescriptorBindingException("Processing the descriptors of the device failed", e));
            }
        }
    }

    protected RemoteDevice describeServices(RemoteDevice currentDevice)
            throws RouterException, DescriptorBindingException, ValidationException {

        List<RemoteService> services = new ArrayList<>();
        collectServices(currentDevice, services);

        Map<UDN, Map<ServiceId, RemoteService>> previous = new HashMap<>();
        if (registeredDevice != null && retry != null && retry.describedServices > 0) {
            for (RemoteService service : registeredDevice.findServices()) {
                previous.computeIfAbsent(service.getDevice().getIdentity().getUdn(), key -> new HashMap<>())
                        .put(service.getServiceId(), service);
            }
        }

        Map<RemoteService, RemoteService> described = new IdentityHashMap<>();
        long budget = getServiceBudget();
        long start = nanoTime();
        // Only requests without a usable answer count, a device that answers all of them is described in one pass
        int failedRequests = 0;
        int firstSkipped = -1;
        int first = retry == null || services.isEmpty() ? 0 : retry.nextServiceIndex % services.size();
        for (int i = 0; i < services.size(); i++) {
            int index = (first + i) % services.size();
            RemoteService service = services.get(index);
            RemoteService old = previous
                    .getOrDefault(service.getDevice().getIdentity().getUdn(), Collections.emptyMap())
                    .get(service.getServiceId());
            if (hasSameDescriptor(service, old)) {
                // Taken over from the registered device, it counts for the limits as if it had been retrieved again
                RemoteService copy = copyService(old);
                long descriptorSize = serviceDescriptorSizes.getOrDefault(old, 0L);
                addDescriptorSize(descriptorSize);
                countServiceItems(copy);
                serviceDescriptorSizes.put(copy, descriptorSize);
                described.put(service, copy);
                continue;
            }
            if (failedRequests >= MAX_REQUESTS_PER_PASS || nanoTime() - start >= budget) {
                if (firstSkipped < 0) {
                    firstSkipped = index;
                }
                continue;
            }
            try {
                RemoteService hydrated = describeService(service);
                if (hydrated != null) {
                    countServiceItems(hydrated);
                    described.put(service, hydrated);
                    continue;
                }
            } catch (DescriptorLimitException e) {
                // Not a failure of this service, the limits refuse the whole device graph
                throw e;
            } catch (DescriptorBindingException | ValidationException e) {
                logger.debug("Could not bind service descriptor: {}", service, e);
            } catch (RouterException e) {
                if (e.getCause() instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                if (Thread.currentThread().isInterrupted()) {
                    throw e;
                }
                logger.debug("Could not retrieve service descriptor: {}", service, e);
            }
            failedRequests++;
        }

        RemoteDevice hydratedDevice = buildDevice(currentDevice, described);
        if (services.stream().anyMatch(service -> !described.containsKey(service))) {
            hydratedDevice.setDescriptorRetry(new RemoteDevice.DescriptorRetry(nanoTime() + RETRY_DELAY,
                    firstSkipped < 0 ? 0 : firstSkipped, described.size()));
        }
        return hydratedDevice;
    }

    /**
     * The time after which a pass starts no more service descriptor requests. It covers several request timeouts, so
     * that a single service which does not answer cannot defer all services that follow it to the next pass.
     */
    private long getServiceBudget() {
        Router router = getUpnpService().getRouter();
        int timeoutSeconds = router == null ? 0 : router.getStreamRequestTimeoutSeconds();
        if (timeoutSeconds <= 0) {
            return SERVICE_BUDGET;
        }
        return Math.max(SERVICE_BUDGET, SERVICE_BUDGET_REQUEST_TIMEOUTS * TimeUnit.SECONDS.toNanos(timeoutSeconds));
    }

    private void collectServices(RemoteDevice device, List<RemoteService> services) {
        if (device.hasServices()) {
            services.addAll(filterExclusiveServices(device.getServices()));
        }
        for (RemoteDevice child : device.getEmbeddedDevices()) {
            if (child != null) {
                collectServices(child, services);
            }
        }
    }

    private static boolean hasSameDescriptor(RemoteService service, RemoteService old) {
        if (old == null || !Objects.equals(service.getServiceType(), old.getServiceType())
                || !Objects.equals(service.getDescriptorURI(), old.getDescriptorURI())
                || !Objects.equals(service.getControlURI(), old.getControlURI())
                || !Objects.equals(service.getEventSubscriptionURI(), old.getEventSubscriptionURI())) {
            return false;
        }
        try {
            return service.getDevice().normalizeURI(service.getDescriptorURI()).toExternalForm()
                    .equals(old.getDevice().normalizeURI(old.getDescriptorURI()).toExternalForm());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static RemoteService copyService(RemoteService service) throws ValidationException {
        Action<RemoteService>[] actions = service.getActions();
        if (actions != null) {
            actions = Arrays.stream(actions).map(Action::deepCopy).toArray(Action[]::new);
        }
        StateVariable<RemoteService>[] stateVariables = service.getStateVariables();
        if (stateVariables != null) {
            stateVariables = Arrays.stream(stateVariables).map(StateVariable::deepCopy).toArray(StateVariable[]::new);
        }
        return service.getDevice().newInstance(service.getServiceType(), service.getServiceId(),
                service.getDescriptorURI(), service.getControlURI(), service.getEventSubscriptionURI(), actions,
                stateVariables);
    }

    private RemoteDevice buildDevice(RemoteDevice currentDevice, Map<RemoteService, RemoteService> described)
            throws ValidationException {
        List<RemoteService> describedServices = new ArrayList<>();
        for (RemoteService service : currentDevice.getServices()) {
            RemoteService hydrated = described.get(service);
            if (hydrated != null) {
                describedServices.add(hydrated);
            }
        }
        List<RemoteDevice> describedEmbeddedDevices = new ArrayList<>();
        for (RemoteDevice child : currentDevice.getEmbeddedDevices()) {
            if (child != null) {
                describedEmbeddedDevices.add(buildDevice(child, described));
            }
        }

        Icon[] iconDupes = new Icon[currentDevice.getIcons().length];
        for (int i = 0; i < currentDevice.getIcons().length; i++) {
            Icon icon = currentDevice.getIcons()[i];
            iconDupes[i] = icon.deepCopy();
        }

        // Yes, we create a completely new immutable graph here
        return currentDevice.newInstance(currentDevice.getIdentity().getUdn(), currentDevice.getVersion(),
                currentDevice.getType(), currentDevice.getDetails(), iconDupes,
                currentDevice.toServiceArray(describedServices), describedEmbeddedDevices);
    }

    /**
     * Adds the actions, arguments, state variables and allowed values of a described service to those of the device
     * graph. The device is refused, before any further service descriptor is retrieved, when the services declare
     * more than {@link Constants#MAX_DESCRIPTOR_GRAPH_SERVICE_ITEMS} of them together.
     */
    private void countServiceItems(RemoteService service) throws DescriptorLimitException {
        Action<RemoteService>[] actions = service.getActions();
        if (actions != null) {
            for (Action<RemoteService> action : actions) {
                describedServiceItems += 1 + action.getArguments().length;
            }
        }
        StateVariable<RemoteService>[] stateVariables = service.getStateVariables();
        if (stateVariables != null) {
            for (StateVariable<RemoteService> stateVariable : stateVariables) {
                String[] allowedValues = stateVariable.getTypeDetails().getAllowedValues();
                describedServiceItems += 1 + (allowedValues == null ? 0 : allowedValues.length);
            }
        }
        if (describedServiceItems > Constants.MAX_DESCRIPTOR_GRAPH_SERVICE_ITEMS) {
            throw new DescriptorLimitException("services",
                    "Services declare more than " + Constants.MAX_DESCRIPTOR_GRAPH_SERVICE_ITEMS
                            + " actions, arguments, state variables and allowed values");
        }
    }

    /**
     * Adds the size of a retrieved descriptor, in bytes, or in characters if it is text already, to those of the
     * device graph. The device is refused, before the descriptor is parsed and before any further service descriptor
     * is retrieved, when the descriptor is larger than {@link Constants#MAX_DESCRIPTOR_BYTES}, or the descriptors
     * are larger than {@link Constants#MAX_DESCRIPTOR_GRAPH_BYTES} together.
     *
     * @return The size of the descriptor
     */
    private long countDescriptorSize(Object descriptor) throws DescriptorLimitException {
        long size = 0;
        if (descriptor instanceof byte[]) {
            size = ((byte[]) descriptor).length;
        } else if (descriptor instanceof String) {
            size = ((String) descriptor).length();
        }
        addDescriptorSize(size);
        return size;
    }

    private void addDescriptorSize(long size) throws DescriptorLimitException {
        retrievedDescriptorSize += size;
        if (size > Constants.MAX_DESCRIPTOR_BYTES) {
            throw new DescriptorLimitException("descriptors",
                    "Descriptor is larger than " + Constants.MAX_DESCRIPTOR_BYTES + " bytes");
        }
        if (retrievedDescriptorSize > Constants.MAX_DESCRIPTOR_GRAPH_BYTES) {
            throw new DescriptorLimitException("descriptors",
                    "Descriptors are larger than " + Constants.MAX_DESCRIPTOR_GRAPH_BYTES + " bytes together");
        }
    }

    protected RemoteService describeService(RemoteService service)
            throws RouterException, DescriptorBindingException, ValidationException {

        URL descriptorURL;
        try {
            descriptorURL = service.getDevice().normalizeServiceURI(service.getDescriptorURI());
        } catch (IllegalArgumentException e) {
            // Not a warning, the device is asked again and again if a service has no descriptor
            logger.debug("Could not normalize service descriptor URL: {}, {}",
                    ModelUtil.toLogString(service.getDescriptorURI()), ModelUtil.toLogString(e.getMessage()));
            return null;
        }

        UpnpServiceConfiguration config = getUpnpService().getConfiguration();
        if (config == null) {
            logger.warn("Configuration not available, cannot retrieve service descriptor: {}",
                    ModelUtil.toLogString(descriptorURL));
            return null;
        }

        StreamRequestMessage serviceDescRetrievalMsg;
        try {
            serviceDescRetrievalMsg = new StreamRequestMessage(UpnpRequest.Method.GET, descriptorURL);
        } catch (IllegalArgumentException e) {
            // Not every URL is a valid URI
            logger.warn("Service descriptor retrieval failed, invalid URL: {}",
                    ModelUtil.toDiagnosticString(descriptorURL));
            return null;
        }

        // Extra headers
        UpnpHeaders headers = config.getDescriptorRetrievalHeaders(service.getDevice().getIdentity());
        if (headers != null) {
            serviceDescRetrievalMsg.getHeaders().putAll(headers);
        }

        logger.debug("Sending service descriptor retrieval message: {}", serviceDescRetrievalMsg);
        StreamResponseMessage serviceDescMsg = getUpnpService().getRouter().send(serviceDescRetrievalMsg);

        if (serviceDescMsg == null) {
            logger.debug("Could not retrieve service descriptor, no response: {}", service);
            return null;
        }

        if (serviceDescMsg.getOperation().isFailed()) {
            logger.warn("Service descriptor retrieval failed: {}, {}", ModelUtil.toLogString(descriptorURL),
                    ModelUtil.toLogString(serviceDescMsg.getOperation().getResponseDetails()));
            return null;
        }

        if (!serviceDescMsg.isContentTypeTextUDA()) {
            logger.debug("Received service descriptor without or with invalid Content-Type: {}", descriptorURL);
            // We continue despite the invalid UPnP message because we can still hope to convert the content
        }

        long descriptorSize = countDescriptorSize(serviceDescMsg.getBody());

        String descriptorContent = serviceDescMsg.getBodyString();
        if (descriptorContent == null || descriptorContent.isEmpty()) {
            logger.warn("Received empty service descriptor: {}", ModelUtil.toLogString(descriptorURL));
            return null;
        }

        logger.debug("Received service descriptor, hydrating service model: {}", serviceDescMsg);
        ServiceDescriptorBinder serviceDescriptorBinder = config.getServiceDescriptorBinderUDA10();

        RemoteService describedService = serviceDescriptorBinder.describe(service, descriptorContent);
        if (describedService != null) {
            serviceDescriptorSizes.put(describedService, descriptorSize);
        }
        return describedService;
    }

    protected List<RemoteService> filterExclusiveServices(RemoteService[] services) {
        UpnpServiceConfiguration config = getUpnpService().getConfiguration();
        if (config == null) {
            logger.debug("Configuration not available, including all services");
            return Arrays.asList(services);
        }

        ServiceType[] exclusiveTypes = config.getExclusiveServiceTypes();

        if (exclusiveTypes == null || exclusiveTypes.length == 0) {
            return Arrays.asList(services);
        }

        List<RemoteService> exclusiveServices = new ArrayList<>();
        for (RemoteService discoveredService : services) {
            for (ServiceType exclusiveType : exclusiveTypes) {
                if (discoveredService.getServiceType().implementsVersion(exclusiveType)) {
                    logger.debug("Including exclusive service: {}", discoveredService);
                    exclusiveServices.add(discoveredService);
                    break;
                } else {
                    logger.debug("Excluding unwanted service: {}", exclusiveType);
                }
            }
        }
        return exclusiveServices;
    }

    /**
     * Check if the descriptor that is going to be retrieved by this task is already being retrieved by another task.
     * Can be used for optimization to prevent submitting tasks that are not going to retrieve a new descriptor.
     * 
     * @param rd The remote device to check
     * @return <code>true</code> the descriptor is currently being retrieved, otherwise <code>false</code>
     * 
     * @throws IllegalArgumentException if the remote device is {@code null}
     */
    public static boolean isRetrievalInProgress(RemoteDevice rd) {
        if (rd == null) {
            throw new IllegalArgumentException("RemoteDevice must not be null!");
        }
        URL location = rd.getIdentity().getDescriptorURL();
        return location != null && activeRetrievals.containsKey(location.toExternalForm());
    }

    public static boolean isDescriptorRetryDue(RemoteDevice registeredDevice) {
        RemoteDevice.DescriptorRetry progress = registeredDevice.getRoot().getDescriptorRetry();
        return progress != null && progress.isDue(System.nanoTime());
    }

    /**
     * The descriptors of the device graph exceed a limit. Unlike a failure of a single service, this refuses the whole
     * device graph.
     */
    private static class DescriptorLimitException extends ValidationException {

        DescriptorLimitException(String propertyName, String message) {
            super("Validation of device graph failed, call getErrors() on exception",
                    List.of(new ValidationError(RemoteDevice.class, propertyName, message)));
        }
    }
}
