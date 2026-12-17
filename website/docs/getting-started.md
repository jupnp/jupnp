---
sidebar_position: 2
---

import Tabs from '@theme/Tabs';
import TabItem from '@theme/TabItem';

# Getting Started

## Adding the dependencies

You need the core library, one HTTP transport, and an SLF4J provider for the log messages.
The Gradle example works in both Kotlin and Groovy build scripts.

<Tabs groupId="build-tool">
<TabItem value="maven" label="Maven">

```xml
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
<dependency>
    <groupId>org.slf4j</groupId>
    <artifactId>slf4j-simple</artifactId>
    <version>${slf4j.version}</version>
</dependency>
```

</TabItem>
<TabItem value="gradle" label="Gradle">

```kotlin
dependencies {
    implementation("org.jupnp:org.jupnp:${jupnpVersion}")
    implementation("org.jupnp:org.jupnp.transport.jetty9:${jupnpVersion}")
    runtimeOnly("org.slf4j:slf4j-simple:${slf4jVersion}")
}
```

</TabItem>
</Tabs>

You can use `org.jupnp.transport.jetty12` instead of `org.jupnp.transport.jetty9` when running on Java 17 or newer.
Add exactly one of them, see [Configuring network transports](advanced.md#configuring-network-transports) for the differences.

The optional `org.jupnp.support` library helps with writing UPnP AV, DLNA and Internet gateway applications.

If you are upgrading from jUPnP 3.x, see [Migrating from 3.x to 4.x](migration.md).

## Discovering devices

This is how you use jUPnP:

```java
package ...;

import org.jupnp.DefaultUpnpServiceConfiguration;
import org.jupnp.UpnpService;
import org.jupnp.UpnpServiceImpl;
import org.jupnp.model.message.header.STAllHeader;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.registry.Registry;
import org.jupnp.registry.RegistryListener;

/**
 * Runs a simple UPnP discovery procedure.
 */
public class Main {

    public static void main(String[] args) throws Exception {

        // UPnP discovery is asynchronous, we need a callback
        RegistryListener listener = new RegistryListener() {

            @Override
            public void remoteDeviceDiscoveryStarted(Registry registry, RemoteDevice device) {
                System.out.println("Discovery started: " + device.getDisplayString());
            }

            @Override
            public void remoteDeviceDiscoveryFailed(Registry registry, RemoteDevice device, Exception e) {
                System.out.println("Discovery failed: " + device.getDisplayString() + " => " + e);
            }

            @Override
            public void remoteDeviceAdded(Registry registry, RemoteDevice device) {
                System.out.println("Remote device available: " + device.getDisplayString());
            }

            @Override
            public void remoteDeviceUpdated(Registry registry, RemoteDevice device) {
                System.out.println("Remote device updated: " + device.getDisplayString());
            }

            @Override
            public void remoteDeviceRemoved(Registry registry, RemoteDevice device) {
                System.out.println("Remote device removed: " + device.getDisplayString());
            }

            @Override
            public void localDeviceAdded(Registry registry, LocalDevice device) {
                System.out.println("Local device added: " + device.getDisplayString());
            }

            @Override
            public void localDeviceRemoved(Registry registry, LocalDevice device) {
                System.out.println("Local device removed: " + device.getDisplayString());
            }

            @Override
            public void beforeShutdown(Registry registry) {
                System.out.println("Before shutdown, the registry has devices: "
                    + registry.getDevices().size());
            }

            @Override
            public void afterShutdown() {
                System.out.println("Shutdown of registry complete!");
            }
        };

        // This will create necessary network resources for UPnP right away
        System.out.println("Starting jUPnP...");
        UpnpService upnpService = new UpnpServiceImpl(new DefaultUpnpServiceConfiguration());
        upnpService.startup();
        upnpService.getRegistry().addListener(listener);

        // Send a search message to all devices and services, they should respond soon
        System.out.println("Sending SEARCH message to all devices...");
        upnpService.getControlPoint().search(new STAllHeader());

        // Let's wait 10 seconds for them to respond
        System.out.println("Waiting 10 seconds before shutting down...");
        Thread.sleep(10000);

        // Release all resources and advertise BYEBYE to other UPnP devices
        System.out.println("Stopping jUPnP...");
        upnpService.shutdown();
    }
}
```

If you don't use a build tool that resolves transitive dependencies, you need these JARs on your classpath to build and run this code:

- `org.jupnp-x.y.z.jar` and `slf4j-api`
- For Jetty 9.4: `org.jupnp.transport.jetty9-x.y.z.jar`, `org.jupnp.transport.javax.servlet-x.y.z.jar`, `javax.servlet-api`, and `jetty-client`, `jetty-server` and `jetty-servlet` with their dependencies
- For Jetty 12: `org.jupnp.transport.jetty12-x.y.z.jar`, and `jetty-client` and `jetty-server` with their dependencies

## Java modules (JPMS)

The Java libraries contain module descriptors generated by bnd alongside their OSGi metadata.
Their module names match their artifact IDs, for example `org.jupnp`, `org.jupnp.support`, `org.jupnp.transport.jetty9`, and `org.jupnp.transport.jetty12`.
The minimum Java version remains 11, or 17 for the Jetty 12 transport and the `jakarta` libraries.
The Android library does not use JPMS.

Add the libraries and their runtime dependencies to the module path and declare the modules your application uses in `module-info.java`:

```java
module com.example.upnp {
    requires org.jupnp;
    requires org.jupnp.support; // Only when using the extra support library

    // jUPnP reflects on annotated services, including their private state variables.
    opens com.example.upnp.services to org.jupnp;
}
```

Include exactly one transport implementation on the module path.
jUPnP declares its service consumption and the Jetty transports declare their providers, so Java discovers the transport without an application-level `requires` directive for it.
OSGi is optional for standalone usage; its API JARs are not needed on the module path.

Compile and launch your application with the usual JPMS options, for example:

```shell
javac --module-path lib -d out src/module-info.java src/com/example/upnp/Main.java
java --module-path lib:out --module com.example.upnp/com.example.upnp.Main
```

On Windows, use `;` instead of `:` to separate module path entries.
Applications using the JDK HTTP server transport classes directly should also declare `requires jdk.httpserver;`.
Applications using the classpath can continue to do so.
