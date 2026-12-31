---
sidebar_position: 8
---

import Tabs from '@theme/Tabs';
import TabItem from '@theme/TabItem';

# Migrating from 3.x to 4.x

The main change in jUPnP 4.x is that the HTTP transport is no longer part of the core library.
Every application has to select a transport, either Jetty 9.4 or Jetty 12.
Applications that only use the `UpnpService`, `ControlPoint` and `Registry` usually don't have to change any code for this, only their dependencies.

This page describes what changed since jUPnP 3.0.6 and what you have to do to upgrade.

## Checklist

| Your application                                                        | What to do                                                                          |
|-------------------------------------------------------------------------|-------------------------------------------------------------------------------------|
| Uses jUPnP as a plain Java library                                      | [Replace the Jetty dependencies with a transport](#replace-the-jetty-dependencies) |
| Uses the jUPnP BOM                                                      | [Declare the artifacts you use](#update-the-bom)                                    |
| Runs on Android                                                         | [Remove the Jetty dependencies](#android)                                           |
| Runs in an OSGi framework                                               | [Install a transport bundle](#osgi)                                                 |
| Uses classes of `org.jupnp.transport`                                   | [Update the imports](#moved-classes)                                                |
| Extends a `UpnpServiceConfiguration` or other jUPnP classes             | [Check your configuration and subclasses](#custom-configurations-and-subclasses)    |
| Provides services with allowed values or ranges                         | [Check the validation of action arguments](#validation-of-action-arguments)         |
| Uses `org.jupnp.support`                                                | [Check the changed AV classes](#av-support)                                         |
| Uses `org.jupnp.osgi`                                                   | [Check the changed values](#osgi-upnp-device-service)                               |
| Uses devices or control points with host names or very large descriptors | [Check the limits and network checks](#limits-and-network-checks)                   |

## Requirements

The minimum versions did not change: jUPnP still requires Java 11, or Android 8.0 (API level 26).

These new artifacts require Java 17:

- `org.jupnp.transport.jetty12`
- `org.jupnp.transport.jakarta.servlet`
- `org.jupnp.transport.jakarta.whiteboard`

The command line tool also requires Java 17 now, because it uses Jetty 12.

## Dependencies

The Gradle examples on this page work in both Kotlin and Groovy build scripts.

### Replace the Jetty dependencies

With jUPnP 3.x you had to add the Jetty and servlet libraries used by the core library yourself:

<Tabs groupId="build-tool">
<TabItem value="maven" label="Maven">

```xml
<!-- jUPnP 3.x -->
<dependency>
    <groupId>org.jupnp</groupId>
    <artifactId>org.jupnp</artifactId>
    <version>3.0.6</version>
</dependency>
<dependency>
    <groupId>org.eclipse.jetty</groupId>
    <artifactId>jetty-client</artifactId>
    <version>${jetty.version}</version>
</dependency>
<dependency>
    <groupId>org.eclipse.jetty</groupId>
    <artifactId>jetty-servlet</artifactId>
    <version>${jetty.version}</version>
</dependency>
```

</TabItem>
<TabItem value="gradle" label="Gradle">

```kotlin
// jUPnP 3.x
dependencies {
    implementation("org.jupnp:org.jupnp:3.0.6")
    implementation("org.eclipse.jetty:jetty-client:${jettyVersion}")
    implementation("org.eclipse.jetty:jetty-servlet:${jettyVersion}")
}
```

</TabItem>
</Tabs>

With jUPnP 4.x you add a transport instead, which depends on the libraries it needs:

<Tabs groupId="build-tool">
<TabItem value="maven" label="Maven">

```xml
<!-- jUPnP 4.x -->
<dependency>
    <groupId>org.jupnp</groupId>
    <artifactId>org.jupnp</artifactId>
    <version>${jupnp.version}</version>
</dependency>
<dependency>
    <groupId>org.jupnp</groupId>
    <artifactId>org.jupnp.transport.jetty9</artifactId>
    <version>${jupnp.version}</version>
</dependency>
```

</TabItem>
<TabItem value="gradle" label="Gradle">

```kotlin
// jUPnP 4.x
dependencies {
    implementation("org.jupnp:org.jupnp:${jupnpVersion}")
    implementation("org.jupnp:org.jupnp.transport.jetty9:${jupnpVersion}")
}
```

</TabItem>
</Tabs>

Add exactly one of these transports:

| Artifact                                 | Jetty | Java | Servlet API     | Android |
|------------------------------------------|-------|------|-----------------|:-------:|
| `org.jupnp:org.jupnp.transport.jetty9`   | 9.4   | 11   | `javax.servlet` |   YES   |
| `org.jupnp:org.jupnp.transport.jetty12`  | 12.1  | 17   | Not used        |    NO   |

Use `org.jupnp.transport.jetty9` to keep the transport of jUPnP 3.x.
Use `org.jupnp.transport.jetty12` if your application runs on Java 17 or newer and does not depend on Jetty 9.4 otherwise.

jUPnP finds the transport automatically, no configuration is needed.
Starting jUPnP fails with an `InitializationException` when it finds no transport or more than one:

- `No usable transport implementation found via ServiceLoader`: add one of the transports to your dependencies.
  If your application is packaged as a single JAR, make sure that the files in `META-INF/services` are kept, or merged if several JARs contain the same file.
- `Multiple transport implementations found via ServiceLoader`: remove one of the transports.

See [Configuring network transports](advanced.md#configuring-network-transports) for how to customize a transport.

### Update the BOM

The BOM `org.jupnp.bom:org.jupnp.bom` now manages the versions of the jUPnP artifacts.
In jUPnP 3.x it did not manage versions, but added the jUPnP artifacts as dependencies when it was used as a dependency.

Import the BOM and declare the artifacts your application uses:

<Tabs groupId="build-tool">
<TabItem value="maven" label="Maven">

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>org.jupnp.bom</groupId>
            <artifactId>org.jupnp.bom</artifactId>
            <version>${jupnp.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>org.jupnp</groupId>
        <artifactId>org.jupnp</artifactId>
    </dependency>
    <dependency>
        <groupId>org.jupnp</groupId>
        <artifactId>org.jupnp.transport.jetty9</artifactId>
    </dependency>
</dependencies>
```

</TabItem>
<TabItem value="gradle" label="Gradle">

```kotlin
dependencies {
    implementation(platform("org.jupnp.bom:org.jupnp.bom:${jupnpVersion}"))
    implementation("org.jupnp:org.jupnp")
    implementation("org.jupnp:org.jupnp.transport.jetty9")
}
```

</TabItem>
</Tabs>

### Java modules

The JARs of jUPnP 4.x contain Java module descriptors, except for `org.jupnp.android`.
If your application uses the module path, see [Java modules (JPMS)](getting-started.md#java-modules-jpms) for the module names and the packages you have to open.
Nothing changes for applications that use the class path.

## Android

`org.jupnp.android` now depends on the Jetty 9.4 transport.
Remove the dependencies on `jetty-client`, `jetty-server`, `jetty-servlet` and the servlet API from your application, unless you use them yourself.
You still have to add an SLF4J provider.

The Jetty 12 transport can't be used on Android.

## OSGi

In jUPnP 3.x the core bundle contained the transport and required an OSGi `HttpService`.
In jUPnP 4.x you have to install one transport bundle and the `HttpService` is optional.

1. Install either `org.jupnp.transport.jetty9` or `org.jupnp.transport.jetty12` with its dependencies.
   The `org.jupnp.transport.jetty9` bundle also needs `org.jupnp.transport.javax.servlet`.
   The `OSGiUpnpServiceConfiguration` is not activated until a transport is available, and does not work when both are installed.
1. If jUPnP has to use the port of the HTTP server in your OSGi framework, as it did in jUPnP 3.x, also install one of the bundles in the table below.
   Without such a bundle the transport opens its own port, which you can configure with the `streamListenPort` property.

| HTTP server of the OSGi framework            | Bundle                                   | Also needs                            | Java |
|----------------------------------------------|------------------------------------------|---------------------------------------|------|
| `HttpService`, for example Pax Web 8         | `org.jupnp.transport.javax.httpservice`  | `org.jupnp.transport.javax.servlet`   | 11   |
| Jakarta HTTP Whiteboard, for example Pax Web 11 | `org.jupnp.transport.jakarta.whiteboard` | `org.jupnp.transport.jakarta.servlet` | 17   |

The configuration properties of the PID `org.jupnp` did not change.
If a reverse proxy forwards requests to the HTTP server of the OSGi framework, set `httpProxyPort`.
Without it, jUPnP only answers requests received on an address it uses itself, and not requests to `localhost`.
A port in the `callbackURI` property has the same effect as `httpProxyPort`.

### Using DefaultUpnpServiceConfiguration in OSGi

The `DefaultUpnpServiceConfiguration` finds the transport with `ServiceLoader`.
In OSGi this requires a service loader mediator, such as [Apache Aries SPI Fly](https://aries.apache.org/documentation/modules/spi-fly.html).

Alternatively, obtain the transport with Declarative Services:

```java
@Component(service = UpnpServiceConfiguration.class)
public class MyUpnpServiceConfiguration extends DefaultUpnpServiceConfiguration {

    private final TransportConfiguration transportConfiguration;

    @Activate
    public MyUpnpServiceConfiguration(@Reference TransportConfiguration transportConfiguration) {
        this.transportConfiguration = transportConfiguration;
    }

    @Override
    protected TransportConfiguration getTransportConfiguration() {
        return transportConfiguration;
    }
}
```

## Moved classes

The classes of the transports were moved to the new artifacts.
Classes in other packages were not moved.

| jUPnP 3.x                                                     | jUPnP 4.x                                                        |
|---------------------------------------------------------------|------------------------------------------------------------------|
| `org.jupnp.transport.impl.jetty.JettyServletContainer`        | `org.jupnp.transport.jetty9.Jetty9ServletContainer`              |
| `org.jupnp.transport.impl.jetty.JettyStreamClientImpl`        | `org.jupnp.transport.jetty9.Jetty9StreamClientImpl`              |
| `org.jupnp.transport.impl.jetty.JettyTransportConfiguration`  | `org.jupnp.transport.jetty9.Jetty9TransportConfiguration`        |
| `org.jupnp.transport.impl.jetty.StreamClientConfigurationImpl` | `org.jupnp.transport.jetty9.Jetty9StreamClientConfigurationImpl` |
| `org.jupnp.transport.impl.jetty.HeaderUtil`                   | `org.jupnp.transport.jetty9.HeaderUtil`                          |
| `org.jupnp.transport.impl.Servlet*`                           | `org.jupnp.transport.javax.servlet.Servlet*`                     |
| `org.jupnp.transport.impl.async.*`                            | `org.jupnp.transport.javax.servlet.async.*`                      |
| `org.jupnp.transport.impl.blocking.*`                         | `org.jupnp.transport.javax.servlet.blocking.*`                   |
| `org.jupnp.transport.impl.osgi.*`                             | `org.jupnp.transport.javax.httpservice.*`                        |
| `org.jupnp.transport.spi.ServletContainerAdapter`             | `org.jupnp.transport.javax.servlet.ServletContainerAdapter`      |

In addition:

- The methods of `org.jupnp.http.RequestInfo` with an `HttpServletRequest` parameter moved to `org.jupnp.transport.javax.servlet.ServletRequestInfo`.
- `HttpServiceServletContainerAdapter.getInstance(...)` was removed, the adapter is created by the `HttpServiceSharedStreamServerProvider` component.
- The `jakarta.servlet` versions of the servlet classes are in `org.jupnp.transport.jakarta.servlet`.
- `org.jupnp.transport.impl.StreamClientConfigurationImpl` is a new class that does not depend on the transport.
  Use it with `TransportConfiguration.createStreamClient(...)`, which applies its timeouts and retry settings, or with the `Jetty12StreamClientImpl`.
  You only need the `Jetty9StreamClientConfigurationImpl` if you create a `Jetty9StreamClientImpl` yourself.
- Create a separate `TransportConfiguration` for each UPnP stack that runs at the same time.
  With the same `Jetty12TransportConfiguration`, the second stack starts without network: its router logs an error and stays disabled.

## Custom configurations and subclasses

### Executors

The `DefaultUpnpServiceConfiguration` now uses separate executors, so that slow devices can't block the rest of the UPnP stack:

| Factory method                          | Used for                                                                                       | Thread names             |
|-----------------------------------------|------------------------------------------------------------------------------------------------|--------------------------|
| `createDefaultExecutorService()`        | Processing of UPnP messages and notification of listeners                                      | `jupnp-`                 |
| `createStreamClientExecutorService()`   | HTTP requests                                                                                  | `jupnp-request-`         |
| `createEventDeliveryExecutorService()`  | Sending events to the subscribers of your services                                             | `jupnp-event-`           |
| `createTransportExecutorService()`      | Receiving datagrams, the HTTP server, and the registry maintenance                             | `jupnp-transport-`       |
| `createSearchResponseScheduler()`       | Delaying the responses to search requests                                                      | `jupnp-search-responses` |

If you override `createDefaultExecutorService()` to control all threads of jUPnP, you have to override the other methods too.

If you override `createStreamClient()`, pass `getStreamClientExecutorService()` to the configuration of the client instead of `getSyncProtocolExecutorService()`.
The latter has a limited number of threads, which can all be waiting for responses that the client can't process without a free thread.

### Implementing UpnpServiceConfiguration

`UpnpServiceConfiguration` has new methods.
They all have a default implementation, so your own implementations still compile:

| Method                          | Description                                                                         | Default                                                                  |
|---------------------------------|-------------------------------------------------------------------------------------|--------------------------------------------------------------------------|
| `getRemoteDeviceMaxCount()`     | Maximum number of remote root devices in the `Registry`                             | 1000                                                                     |
| `getRemoteDescriptorsMaxSize()` | Maximum size of the descriptors of all remote devices in the `Registry`             | 1/16 of the maximum heap size, at least 16 MiB and at most 256 MiB       |
| `getLocalSubscriptionMaxCount()` | Maximum number of event subscriptions on local services                             | 1000                                                                     |
| `getEventDeliveryExecutor()`    | Executor that sends events to the subscribers of local services                     | `getAsyncProtocolExecutor()`                                             |
| `executeInitialEvent(Runnable)` | Schedules the first event of a subscription                                         | Uses `getEventDeliveryExecutor()`                                        |
| `getSearchResponseScheduler()`  | Scheduler that delays search responses, as required by the UPnP specification       | `null`, search responses are sent without a delay                        |

If you implement the interface without extending `DefaultUpnpServiceConfiguration`, consider providing a separate bounded executor for events and a scheduler for search responses.

### Other API changes

| Class                            | Change                                                                                                                                                  |
|----------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------|
| `ReceivingSearch`                | `waitBeforeExecution()` no longer delays search responses, override `scheduleReply(Runnable, int)` instead                                              |
| `RegistryImpl`                   | The protected field `resourceItems` is a `Map<URI, RegistryItem>` instead of a `Set`                                                                    |
| `TransportConfigurationProvider` | No longer has a public constructor, use `getDefaultTransportConfiguration()`                                                                            |
| `OSGiUpnpServiceConfiguration`   | The fields and methods for the `HttpService` were removed, and `activate(BundleContext, Map)` was changed to `activate(Map)`                              |
| `Channel`                        | The constant `B` was added, check `switch` statements that handle all channels                                                                          |
| `StreamClient`                   | `stop()` must abort the requests in progress, and `sendRequest()` must return `null` after `stop()`, see below                                          |
| `RouterImpl`                     | `disable()` and `shutdown()` abort the requests in progress, and no longer fail with a timeout because of them                                          |

If you implement `StreamClient`, a thread can still wait in `sendRequest()` while another one calls `stop()`, or call `sendRequest()` afterwards.
In both cases it must return `null` without waiting for the timeout.

An existing override of `waitBeforeExecution()` in a subclass of `ReceivingSearch` still compiles and is still called, so its wait is added to the scheduled delay.

## Changed behavior

### Validation of action arguments

jUPnP now checks the arguments of incoming actions against the allowed values and the range of the related state variable.
An action with an invalid argument fails with the UPnP error `601`, without calling your action method.
In jUPnP 3.x, your action method received these arguments.

If your service accepts more values than it declares, disable the check with `enforceAllowedValues = false`.
If your service specification defines another error code, set it with `allowedValueErrorCode`.
See [Validation of incoming action arguments](creating-services.md#validation-of-incoming-action-arguments) for examples.

### Errors of action methods

If an action method throws an exception other than `ActionException`, the control point receives the message of this exception as error description, or its class name if it has no message of its own, like `new RuntimeException(cause)`.
In previous versions it received the message of the innermost cause, which could reveal internal details of your application.
The cause of the `ActionException` returned by `ActionInvocation#getFailure()` is now the exception your method has thrown, not its innermost cause.
Throw an `ActionException` to choose the error code and the description yourself, see [Reporting errors of an action](creating-services.md#reporting-errors-of-an-action).

### Discovery and registry listeners

- If some service descriptors of a device can't be retrieved or parsed, the device is now added to the `Registry` with its remaining services.
  In jUPnP 3.x one unusable service descriptor could prevent that a device was added at all.
  Always check whether `findService(...)` returns `null`, also for services that are required by the device type.
- jUPnP retrieves the missing service descriptors again when the device announces itself.
  If this succeeds, listeners receive `remoteDeviceRemoved()` for the incomplete device, followed by `remoteDeviceAdded()` for the complete one.
  Obtain `Service` and `Action` instances from the new `RemoteDevice` instead of keeping the old ones.
- Listeners are notified in order for each root device.
  If a listener is slow, updates which are already outdated can be skipped.
- A UDN of more than 255 characters is rejected.

### Events

- An event is sent to the callback URLs of a subscriber until one of them accepts it.
  jUPnP no longer sends the same event to the other URLs.
- The subscription ends when a subscriber responds with the HTTP status `412` (Precondition Failed).
- When jUPnP is shut down, it cancels its subscriptions to remote devices for a limited time: 5 seconds more than the timeout of a request, and at least 15 seconds.
  The subscriptions that are left then end with the reason `UNSUBSCRIBE_FAILED`.

### AV support

These changes are in `org.jupnp.support`:

- The `VolumeDB` values in a `LastChange` event are signed, as required by the specification.
- `TransportState.CUSTOM` and `TransportStatus.CUSTOM` no longer contain the value of the device, because all devices shared the same constant.
  Use `getCurrentTransportStateValue()` and `getCurrentTransportStatusValue()` of `TransportInfo` to read a vendor-defined value.
  Use `TransportInfo.fromValues(...)` to return one from your own service.
  The method `setValue()` of both enums is deprecated and has no effect.
- The default implementation of `SelectPreset` in the RenderingControl service only accepts `FactoryDefaults`, other presets fail with the error `701`.
  Override the method if your device supports other presets.

### OSGi UPnP Device Service

These changes are in `org.jupnp.osgi`:

- Values of the type `ui4` use the full unsigned range.
- Values of the types `bin.base64` and `bin.hex` are the decoded `byte[]`.
- Arguments and state variables without a value are missing in the `Dictionary`, check for `null` when you read them.
- A subscription that was lost is established again when the device announces itself.
- The property `UPnP.device.UDN` of an exported device can be written with or without the prefix `uuid:`, the prefix is no longer added twice.
  If your bundle uses the prefix, control points see the device with a new UDN, for example `uuid:X` instead of `uuid:uuid:X`.
- `UPnPIcon#getInputStream()` loads the icon of a remote device completely before it returns.
  It uses the HTTP client of jUPnP, and throws an `IOException` if the request takes longer than its timeout (`timeoutSeconds`, 10 seconds by default) or if the icon is larger than 2 MiB.
  The URL of the icon must have the same IP address as the device descriptor, and redirects are not followed.
- Icons of remote devices must have an `image` media type, SVG and other XML formats are not supported.
  `UPnPIcon#getInputStream()` throws an `IOException` if the device descriptor or the response has another media type. A missing media type and a response with `application/octet-stream` are accepted.
  `UPnPIcon#getMimeType()` returns the media type of the device descriptor in lower case and without parameters, or `application/octet-stream` if it is missing or not supported.

## Limits and network checks

jUPnP 4.x limits how much a single device or control point can use, and checks the addresses used by them.
These limits are sufficient for normal devices, check them if a device is no longer found or usable.

### Addresses

- The HTTP server of jUPnP only accepts requests with an IP address or `localhost` in the `Host` header, and responds with the status `400` to others.
  Control points use the address that jUPnP advertises, which is always an IP address.
  Use an IP address if you access a descriptor yourself, for example in a browser or through a reverse proxy.
- The location of a device descriptor must contain an IP address, without a zone ID.
  A device that announces a host name is no longer added to the registry.
- The URLs of the service descriptors and the control and event URLs of a device must have the same IP address as its descriptor.

### Devices and descriptors

| Limit                                                                                       | Value           |
|---------------------------------------------------------------------------------------------|-----------------|
| Size of a descriptor                                                                        | 512 KiB         |
| Size of all descriptors of a root device together                                           | 4 MiB           |
| Number of devices, services and icons in a device descriptor together                       | 256             |
| Number of actions, arguments, state variables and allowed values in a service descriptor    | 4096            |
| The same for all service descriptors of a root device together                              | 32768           |
| Length of a URL in a descriptor                                                             | 8192 characters |
| Maximum age of an advertisement                                                             | 1 day           |
| Duration of an event subscription to a local service                                        | 1 day           |
| Size of the body of a request received by the HTTP server                                   | 4 MiB           |

These limits can't be configured, except for the maximum age of an advertisement.
The value of `getRemoteDeviceMaxAgeSeconds()` in the `UpnpServiceConfiguration` replaces the age sent by the device and can be longer than 1 day, see [Maximum age of remote devices](advanced.md#maximum-age-of-remote-devices).
The limits for the number and total size of all devices can be changed in the `UpnpServiceConfiguration`, see [Implementing UpnpServiceConfiguration](#implementing-upnpserviceconfiguration).

### XML documents

jUPnP rejects XML documents with a document type declaration (`<!DOCTYPE ...>`), independent of the XML parser of the platform.
This applies to descriptors, action and event messages, `LastChange` values, DIDL-Lite content, and all other documents parsed with the `parse(...)` methods of `SAXParser` and `DOMParser`.

If you override `SAXParser.create()` or `DOMParser.createFactory(...)` to use your own XML parser, configure it to reject these documents too.

### Connection manager and port mapping

- `AbstractPeeringConnectionManagerService` accepts 32 active connections, and then fails with the error `704`.
  Override `getMaxActiveConnections()` to change this.
  Override `getMaxArgumentLength()` if your control points send arguments of more than 1024 characters.
- `createConnectionWithPeer()` and `closeConnectionWithPeer()` no longer hold the monitor of the service while the peer is called, so other threads can change the connections in the meantime.
  Your `peerFailure()` method is also called without the monitor, use your own synchronization there if you need it.
  Do not call these methods in a `synchronized` method of the service, actions can't be executed until the peer has answered.
- `PortMappingListener` configures at most 32 gateways.
  Use the constructor with the `maxGateways` parameter to change this.
