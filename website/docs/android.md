---
sidebar_position: 6
---

import Tabs from '@theme/Tabs';
import TabItem from '@theme/TabItem';

# jUPnP on Android

jUPnP Core provides a UPnP stack for Android applications.
Typically you'd write control point applications, as most Android systems today are small hand-held devices.
You can however also write UPnP server applications on Android, all features of jUPnP Core are supported.

Android 8.0 (API level 26) or newer is required for jUPnP 3.x and 4.x, use jUPnP 2.x to support older Android versions.
The default desugaring of the Android Gradle plugin is sufficient, jUPnP does not need core library desugaring.

:::note

**jUPnP on the Android emulator**

At the time of writing, receiving UDP Multicast datagrams was not supported by the Android emulator.
The emulator will send (multicast) UDP datagrams, however.
You will be able to send a multicast UPnP search and receive UDP unicast responses, therefore discover existing running devices.
You will not discover devices which have been turned on after your search, and you will not receive any message when a device is switched off.
Other control points on your network will not discover your local Android device/services at all.
All of this can be confusing when testing your application, so unless you really understand what works and what doesn't, you might want to use a real device instead.

:::

## Configuring the application service

You could instantiate the jUPnP `UpnpService` as usual in your Android application's main activity.
On the other hand, if several activities in your application require access to the UPnP stack, a better design would utilize a background `android.app.Service`.
Any activity that wants to access the UPnP stack can then bind and unbind from this service as needed.

The interface of such a service component is available in jUPnP as `org.jupnp.android.AndroidUpnpService`:

```java
public interface AndroidUpnpService {

    /**
     * @return The actual main instance and interface of the UPnP service.
     */
    UpnpService get();

    /**
     * @return The configuration of the UPnP service.
     */
    UpnpServiceConfiguration getConfiguration();

    /**
     * @return The registry of the UPnP service.
     */
    Registry getRegistry();

    /**
     * @return The client API of the UPnP service.
     */
    ControlPoint getControlPoint();
}
```

An activity typically accesses the `Registry` of known UPnP devices or searches for and controls UPnP devices with the `ControlPoint`.

You have to configure the built-in implementation of this service component in your `AndroidManifest.xml`, along with various required permissions:

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
          package="org.jupnp.demo.android.browser">

    <uses-permission android:name="android.permission.INTERNET"/>
    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE"/>
    <uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE"/>
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
    <uses-permission android:name="android.permission.WAKE_LOCK"/>

    <uses-sdk
            android:targetSdkVersion="26"
            android:minSdkVersion="26"/>

    <application
            android:icon="@drawable/appicon"
            android:label="@string/appName"
            android:allowBackup="false">

        <activity android:name=".BrowserActivity">
            <intent-filter>
                <action android:name="android.intent.action.MAIN"/>
                <category android:name="android.intent.category.LAUNCHER"/>
            </intent-filter>
        </activity>

        <service android:name="org.jupnp.android.AndroidUpnpServiceImpl"/>

        <!-- Or a custom service configuration, also use this class in bindService()!
        <service android:name=".BrowserUpnpService"/>
        -->

    </application>

</manifest>
```

If a WiFi interface is present, jUPnP requires access to the interface.
jUPnP will automatically detect when network interfaces are switched on and off and handle this situation gracefully: Any client operation will result in a "no response from server" state when no network is available.
Your client code has to handle such a situation anyway.

jUPnP uses a custom configuration on Android, the `AndroidUpnpServiceConfiguration`, utilizing the Jetty 9.4 transport, the `RecoveringUDA10DeviceDescriptorBinderImpl` and the `UDA10ServiceDescriptorBinderSAXImpl`.
See the Javadoc of the class for more information.

*The Jetty 9.4 transport is required to use jUPnP on Android, the Jetty 12 transport does not support it!*

For example, these dependencies are usually required for jUPnP to work on Android.
The Gradle example works in both Kotlin and Groovy build scripts.

<Tabs groupId="build-tool">
<TabItem value="gradle" label="Gradle">

```kotlin
dependencies {
    implementation("org.jupnp:org.jupnp.android:${jupnpVersion}")
    runtimeOnly("org.slf4j:slf4j-jdk14:${slf4jVersion}")
}
```

</TabItem>
<TabItem value="maven" label="Maven">

```xml
<dependency>
    <groupId>org.jupnp</groupId>
    <artifactId>org.jupnp.android</artifactId>
    <version>${jupnp.version}</version>
</dependency>
<dependency>
    <groupId>org.slf4j</groupId>
    <artifactId>slf4j-jdk14</artifactId>
    <version>${slf4j.version}</version>
</dependency>
```

</TabItem>
</Tabs>

`org.jupnp.android` already depends on `org.jupnp` and the Jetty 9.4 transport (`org.jupnp.transport.jetty9`, which in turn pulls in `jetty-server`, `jetty-servlet` and `jetty-client`), so you don't need to add those yourself -- just an SLF4J provider, since libraries never dictate which one you use.

The service component starts and stops the UPnP system when the service component is created and destroyed.
This depends on how you access the service component from within your activities.

## Shrinking the application with R8

jUPnP uses reflection to create objects and to read annotations and the names of classes.
The `org.jupnp.android` and `org.jupnp.support` libraries contain the keep rules that R8 needs for this, the Android Gradle plugin applies them automatically.
They extend the default rules of Android, so use `getDefaultProguardFile('proguard-android-optimize.txt')` in your build.

R8 can't see that some classes of your application are needed when you annotate your own services.
Add rules for these classes to your application:

- Enums that are only used as `allowedValuesEnum` of a `@UpnpStateVariable`
- Classes in the `stringConvertibleTypes` of a `@UpnpService`, unless they are the type of a field annotated with `@UpnpStateVariable`

For example:

```text
-keep,allowobfuscation enum com.example.Color {
    public static **[] values();
}
-keepclassmembers class com.example.Label {
    public <init>(java.lang.String);
}
```

## Accessing the service from an activity

The lifecycle of service components in Android is well defined.
The first activity which binds to a service will start the service if it is not already running.
When no activity is bound to the service any more, the operating system will destroy the service.

Let's write a simple UPnP browsing activity.
It shows all devices on your network in a list and it has a menu option which triggers a search action.
The activity connects to the UPnP service and then listens to any device additions or removals in the `Registry`, so the displayed list of devices is kept up-to-date:

<Tabs groupId="language">
<TabItem value="kotlin" label="Kotlin">

```kotlin
class BrowserActivity : Activity() {

    private val registryListener = BrowseRegistryListener()

    private lateinit var listAdapter: ArrayAdapter<DeviceDisplay>

    private var upnpService: AndroidUpnpService? = null

    private val serviceConnection = object : ServiceConnection {

        override fun onServiceConnected(className: ComponentName, service: IBinder) {
            val connectedService = service as AndroidUpnpService
            upnpService = connectedService
            val registry = connectedService.registry

            // Clear the list
            listAdapter.clear()

            // Get ready for future device advertisements
            registry.addListener(registryListener)

            // Now add all devices to the list we already know about
            for (device in registry.devices) {
                registryListener.deviceAdded(registry, device)
            }

            // Search asynchronously for all devices, they will respond soon
            connectedService.controlPoint.search()
        }

        override fun onServiceDisconnected(className: ComponentName) {
            upnpService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1)
        setContentView(ListView(this).apply { adapter = listAdapter })

        // This will start the UPnP service if it wasn't already started
        applicationContext.bindService(
            Intent(this, AndroidUpnpServiceImpl::class.java),
            serviceConnection,
            Context.BIND_AUTO_CREATE
        )
    }

    override fun onDestroy() {
        super.onDestroy()

        upnpService?.registry?.removeListener(registryListener)

        // This will stop the UPnP service if nobody else is bound to it
        applicationContext.unbindService(serviceConnection)
    }
    // ...
}
```

</TabItem>
<TabItem value="java" label="Java">

```java
public class BrowserActivity extends Activity {

    private final BrowseRegistryListener registryListener = new BrowseRegistryListener();

    private ArrayAdapter<DeviceDisplay> listAdapter;

    private AndroidUpnpService upnpService;

    private final ServiceConnection serviceConnection = new ServiceConnection() {

        @Override
        public void onServiceConnected(ComponentName className, IBinder service) {
            upnpService = (AndroidUpnpService) service;
            Registry registry = upnpService.getRegistry();

            // Clear the list
            listAdapter.clear();

            // Get ready for future device advertisements
            registry.addListener(registryListener);

            // Now add all devices to the list we already know about
            for (Device device : registry.getDevices()) {
                registryListener.deviceAdded(registry, device);
            }

            // Search asynchronously for all devices, they will respond soon
            upnpService.getControlPoint().search();
        }

        @Override
        public void onServiceDisconnected(ComponentName className) {
            upnpService = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        listAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);

        ListView listView = new ListView(this);
        listView.setAdapter(listAdapter);
        setContentView(listView);

        // This will start the UPnP service if it wasn't already started
        getApplicationContext().bindService(
            new Intent(this, AndroidUpnpServiceImpl.class),
            serviceConnection,
            Context.BIND_AUTO_CREATE
        );
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();

        if (upnpService != null) {
            upnpService.getRegistry().removeListener(registryListener);
        }

        // This will stop the UPnP service if nobody else is bound to it
        getApplicationContext().unbindService(serviceConnection);
    }
    // ...
}
```

</TabItem>
</Tabs>

We utilize a plain `ListView` and the default layout for list items provided by the Android runtime.
Note that this activity can be your applications main activity, or further up in the stack of a task.
The `listAdapter` is the glue between the device additions and removals on the jUPnP `Registry` and the list of items shown in the user interface.

:::note

**Debug logging on Android**

jUPnP uses SLF4J logging.
Use either DEBUG or TRACE logging level.

:::

The `upnpService` variable is `null` when no backend service is bound to this activity.
Binding and unbinding occurs in the `onCreate()` and `onDestroy()` callbacks, so the activity is bound to the service as long as it is alive.

Binding and unbinding the service is handled with the `ServiceConnection`: On connect, first a listener is added to the `Registry` of the UPnP service.
This listener will process additions and removals of devices as they are discovered on your network, and update the items shown in the user interface list.
The `BrowseRegistryListener` is removed when the activity is destroyed.

Then any already discovered devices are added manually to the user interface, passing them through the listener.
(There might be none if the UPnP service was just started and no device has so far announced its presence.)
Finally, you start asynchronous discovery by sending a search message to all UPnP devices, so they will announce themselves.
This search message is NOT required every time you connect to the service.
It is only necessary once, to populate the registry with all known devices when your (main) activity and application starts.

This is the `BrowseRegistryListener`, its only job is to update the displayed list items:

<Tabs groupId="language">
<TabItem value="kotlin" label="Kotlin">

```kotlin
private inner class BrowseRegistryListener : DefaultRegistryListener() {

    // Optional: show devices while their services are still being retrieved
    override fun remoteDeviceDiscoveryStarted(registry: Registry, device: RemoteDevice) {
        deviceAdded(registry, device)
    }

    // Optional: remove the devices shown by the previous method when their services can't be retrieved
    override fun remoteDeviceDiscoveryFailed(registry: Registry, device: RemoteDevice, e: Exception?) {
        val message = "Discovery failed of '${device.displayString}': $e"
        runOnUiThread { Toast.makeText(this@BrowserActivity, message, Toast.LENGTH_LONG).show() }
        deviceRemoved(registry, device)
    }

    override fun deviceAdded(registry: Registry, device: Device<*, *, *>) {
        val display = DeviceDisplay(device)
        runOnUiThread {
            val position = listAdapter.getPosition(display)
            if (position >= 0) {
                // Device already in the list, re-set new value at same position
                listAdapter.remove(display)
                listAdapter.insert(display, position)
            } else {
                listAdapter.add(display)
            }
        }
    }

    override fun deviceRemoved(registry: Registry, device: Device<*, *, *>) {
        runOnUiThread { listAdapter.remove(DeviceDisplay(device)) }
    }
}
```

</TabItem>
<TabItem value="java" label="Java">

```java
private class BrowseRegistryListener extends DefaultRegistryListener {

    // Optional: show devices while their services are still being retrieved
    @Override
    public void remoteDeviceDiscoveryStarted(Registry registry, RemoteDevice device) {
        deviceAdded(registry, device);
    }

    // Optional: remove the devices shown by the previous method when their services can't be retrieved
    @Override
    public void remoteDeviceDiscoveryFailed(Registry registry, RemoteDevice device, Exception e) {
        String message = "Discovery failed of '" + device.getDisplayString() + "': " + e;
        runOnUiThread(() -> Toast.makeText(BrowserActivity.this, message, Toast.LENGTH_LONG).show());
        deviceRemoved(registry, device);
    }

    @Override
    public void deviceAdded(Registry registry, Device device) {
        DeviceDisplay display = new DeviceDisplay(device);
        runOnUiThread(() -> {
            int position = listAdapter.getPosition(display);
            if (position >= 0) {
                // Device already in the list, re-set new value at same position
                listAdapter.remove(display);
                listAdapter.insert(display, position);
            } else {
                listAdapter.add(display);
            }
        });
    }

    @Override
    public void deviceRemoved(Registry registry, Device device) {
        runOnUiThread(() -> listAdapter.remove(new DeviceDisplay(device)));
    }
}
```

</TabItem>
</Tabs>

The `deviceAdded()` and `deviceRemoved()` methods of the `DefaultRegistryListener` are called for both remote and local devices.

When a new device has been discovered, we don't wait until a fully hydrated (all services retrieved and validated) device metadata model is available, but display the device while discovery is still running.
UPnP uses several XML descriptors to exchange metadata about devices and services, so it can take several seconds before a device and its services are fully available.
The `remoteDeviceDiscoveryStarted()` and `remoteDeviceDiscoveryFailed()` methods are called as soon as possible in the discovery process.
If you only want to display devices that are fully available, remove both methods from the listener.

By the way, devices are equal (`a.equals(b)`) if they have the same UDN, they might not be identical (`a==b`).

The `Registry` will call the listener methods in a separate thread.
You have to update the displayed list data in the thread of the user interface.

The following methods on the activity add a menu with a search action, so a user can refresh the list manually:

<Tabs groupId="language">
<TabItem value="kotlin" label="Kotlin">

```kotlin
class BrowserActivity : Activity() {

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(Menu.NONE, Menu.FIRST, Menu.NONE, R.string.searchLAN)
            .setIcon(android.R.drawable.ic_menu_search)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != Menu.FIRST) {
            return super.onOptionsItemSelected(item)
        }
        upnpService?.let {
            Toast.makeText(this, R.string.searchingLAN, Toast.LENGTH_SHORT).show()
            it.registry.removeAllRemoteDevices()
            it.controlPoint.search()
        }
        return true
    }
    // ...
}
```

</TabItem>
<TabItem value="java" label="Java">

```java
public class BrowserActivity extends Activity {

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, Menu.FIRST, Menu.NONE, R.string.searchLAN)
                .setIcon(android.R.drawable.ic_menu_search);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() != Menu.FIRST) {
            return super.onOptionsItemSelected(item);
        }
        if (upnpService != null) {
            Toast.makeText(this, R.string.searchingLAN, Toast.LENGTH_SHORT).show();
            upnpService.getRegistry().removeAllRemoteDevices();
            upnpService.getControlPoint().search();
        }
        return true;
    }
    // ...
}
```

</TabItem>
</Tabs>

Finally, `DeviceDisplay` is a very simple class that only provides a `toString()` method for rendering the list.
You can display any information about UPnP devices by changing this method:

<Tabs groupId="language">
<TabItem value="kotlin" label="Kotlin">

```kotlin
private data class DeviceDisplay(val device: Device<*, *, *>) {

    override fun toString(): String {
        val name = device.details?.friendlyName ?: device.displayString
        // Display a little star while the services of the device are being retrieved
        return if (device.isFullyHydrated) name else "$name *"
    }
}
```

</TabItem>
<TabItem value="java" label="Java">

```java
private static class DeviceDisplay {

    private final Device device;

    DeviceDisplay(Device device) {
        this.device = device;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof DeviceDisplay && device.equals(((DeviceDisplay) o).device);
    }

    @Override
    public int hashCode() {
        return device.hashCode();
    }

    @Override
    public String toString() {
        DeviceDetails details = device.getDetails();
        String name = details != null && details.getFriendlyName() != null
                ? details.getFriendlyName()
                : device.getDisplayString();
        // Display a little star while the services of the device are being retrieved
        return device.isFullyHydrated() ? name : name + " *";
    }
}
```

</TabItem>
</Tabs>

Instances for the same device have to be equal, so we can remove and add devices from the list manually with the `DeviceDisplay` instance as a convenient handle.
A Kotlin data class provides these equality operations, in Java you have to override them.

So far we have implemented a UPnP control point, next we create a UPnP device with services.

## Creating a UPnP device

The following activity provides a UPnP service, the well known *SwitchPower:1* with a *BinaryLight:1* device:

<Tabs groupId="language">
<TabItem value="kotlin" label="Kotlin">

```kotlin
class LightActivity : Activity(), PropertyChangeListener {

    private val udn = UDN(UUID.randomUUID()) // TODO: Not stable!

    private var upnpService: AndroidUpnpService? = null

    private val serviceConnection = object : ServiceConnection {

        override fun onServiceConnected(className: ComponentName, service: IBinder) {
            val connectedService = service as AndroidUpnpService
            upnpService = connectedService

            // Register the device when this activity binds to the service for the first time
            if (getSwitchPower() == null) {
                try {
                    connectedService.registry.addDevice(createDevice())
                } catch (e: Exception) {
                    Log.e("LightActivity", "Creating BinaryLight device failed", e)
                    Toast.makeText(this@LightActivity, R.string.createDeviceFailed, Toast.LENGTH_SHORT).show()
                    return
                }
            }

            getSwitchPower()?.let {
                // Obtain the state of the power switch and update the UI
                setLightbulb(it.getStatus())

                // Start monitoring the power switch
                it.propertyChangeSupport.addPropertyChangeListener(this@LightActivity)
            }
        }

        override fun onServiceDisconnected(className: ComponentName) {
            upnpService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContentView(R.layout.light)

        applicationContext.bindService(
            Intent(this, AndroidUpnpServiceImpl::class.java),
            serviceConnection,
            Context.BIND_AUTO_CREATE
        )
    }

    override fun onDestroy() {
        super.onDestroy()

        // Stop monitoring the power switch
        getSwitchPower()?.propertyChangeSupport?.removePropertyChangeListener(this)

        applicationContext.unbindService(serviceConnection)
    }

    private fun getSwitchPower(): SwitchPower? {
        val device = upnpService?.registry?.getLocalDevice(udn, true)
        val service = device?.findService(UDAServiceType("SwitchPower", 1))
        return service?.manager?.implementation as SwitchPower?
    }
    // ...
}
```

</TabItem>
<TabItem value="java" label="Java">

```java
public class LightActivity extends Activity implements PropertyChangeListener {

    private final UDN udn = new UDN(UUID.randomUUID()); // TODO: Not stable!

    private AndroidUpnpService upnpService;

    private final ServiceConnection serviceConnection = new ServiceConnection() {

        @Override
        public void onServiceConnected(ComponentName className, IBinder service) {
            upnpService = (AndroidUpnpService) service;

            // Register the device when this activity binds to the service for the first time
            if (getSwitchPower() == null) {
                try {
                    upnpService.getRegistry().addDevice(createDevice());
                } catch (Exception e) {
                    Log.e("LightActivity", "Creating BinaryLight device failed", e);
                    Toast.makeText(LightActivity.this, R.string.createDeviceFailed, Toast.LENGTH_SHORT).show();
                    return;
                }
            }

            SwitchPower switchPower = getSwitchPower();

            // Obtain the state of the power switch and update the UI
            setLightbulb(switchPower.getStatus());

            // Start monitoring the power switch
            switchPower.getPropertyChangeSupport().addPropertyChangeListener(LightActivity.this);
        }

        @Override
        public void onServiceDisconnected(ComponentName className) {
            upnpService = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setContentView(R.layout.light);

        getApplicationContext().bindService(
            new Intent(this, AndroidUpnpServiceImpl.class),
            serviceConnection,
            Context.BIND_AUTO_CREATE
        );
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();

        // Stop monitoring the power switch
        SwitchPower switchPower = getSwitchPower();
        if (switchPower != null) {
            switchPower.getPropertyChangeSupport().removePropertyChangeListener(this);
        }

        getApplicationContext().unbindService(serviceConnection);
    }

    private SwitchPower getSwitchPower() {
        if (upnpService == null) {
            return null;
        }

        LocalDevice device = upnpService.getRegistry().getLocalDevice(udn, true);
        if (device == null) {
            return null;
        }

        LocalService<SwitchPower> service = device.findService(new UDAServiceType("SwitchPower", 1));
        return service.getManager().getImplementation();
    }
    // ...
}
```

</TabItem>
</Tabs>

When the UPnP service is bound, for the first time, we check if the device has already been created by querying the `Registry`.
If not, we create the device and add it to the `Registry`.

:::note

**Generating a stable UDN on Android**

The UDN of a UPnP device is supposed to be stable: It should not change between restarts of the device.
Unfortunately, the jUPnP helper method `UDN.uniqueSystemIdentifier()` doesn't work on Android, see its Javadoc.
Generating a new UUID every time your activity starts might be OK for testing, in production you should generate a UUID once when your application starts for the first time and store the UUID value in your application's preferences.

:::

The activity is also a JavaBean `PropertyChangeListener`, registered with `SwitchPower` service.
Note that this is JavaBean eventing, it has nothing to do with UPnP GENA eventing!
We monitor the state of the service and switch the UI accordingly, turning the light on and off:

<Tabs groupId="language">
<TabItem value="kotlin" label="Kotlin">

```kotlin
class LightActivity : Activity(), PropertyChangeListener {

    override fun propertyChange(event: PropertyChangeEvent) {
        // This is regular JavaBean eventing, not UPnP eventing!
        if (event.propertyName == "status") {
            setLightbulb(event.newValue as Boolean)
        }
    }

    private fun setLightbulb(on: Boolean) {
        runOnUiThread {
            val imageView = findViewById<ImageView>(R.id.light_imageview)
            imageView.setImageResource(if (on) R.drawable.light_on else R.drawable.light_off)
            imageView.setBackgroundColor(if (on) Color.parseColor("#9EC942") else Color.WHITE)
        }
    }
    // ...
}
```

</TabItem>
<TabItem value="java" label="Java">

```java
public class LightActivity extends Activity implements PropertyChangeListener {

    @Override
    public void propertyChange(PropertyChangeEvent event) {
        // This is regular JavaBean eventing, not UPnP eventing!
        if (event.getPropertyName().equals("status")) {
            setLightbulb((Boolean) event.getNewValue());
        }
    }

    private void setLightbulb(boolean on) {
        runOnUiThread(() -> {
            ImageView imageView = findViewById(R.id.light_imageview);
            imageView.setImageResource(on ? R.drawable.light_on : R.drawable.light_off);
            imageView.setBackgroundColor(on ? Color.parseColor("#9EC942") : Color.WHITE);
        });
    }
    // ...
}
```

</TabItem>
</Tabs>

The `createDevice()` method simply instantiates a new `LocalDevice`:

<Tabs groupId="language">
<TabItem value="kotlin" label="Kotlin">

```kotlin
class LightActivity : Activity(), PropertyChangeListener {

    private fun createDevice(): LocalDevice {
        val details = DeviceDetails(
            "Friendly Binary Light",
            ManufacturerDetails("ACME"),
            ModelDetails("AndroidLight", "A light with on/off switch.", "v1")
        )

        @Suppress("UNCHECKED_CAST")
        val service = AnnotationLocalServiceBinder().read(SwitchPower::class.java) as LocalService<SwitchPower>
        service.manager = DefaultServiceManager(service, SwitchPower::class.java)

        return LocalDevice(DeviceIdentity(udn), UDADeviceType("BinaryLight", 1), details, service)
    }
    // ...
}
```

</TabItem>
<TabItem value="java" label="Java">

```java
public class LightActivity extends Activity implements PropertyChangeListener {

    private LocalDevice createDevice() throws ValidationException {
        DeviceDetails details = new DeviceDetails(
            "Friendly Binary Light",
            new ManufacturerDetails("ACME"),
            new ModelDetails("AndroidLight", "A light with on/off switch.", "v1")
        );

        LocalService<SwitchPower> service = new AnnotationLocalServiceBinder().read(SwitchPower.class);
        service.setManager(new DefaultServiceManager<>(service, SwitchPower.class));

        return new LocalDevice(new DeviceIdentity(udn), new UDADeviceType("BinaryLight", 1), details, service);
    }
    // ...
}
```

</TabItem>
</Tabs>

Import the `PropertyChangeSupport`, `PropertyChangeListener` and `PropertyChangeEvent` classes from the `org.jupnp.internal.compat.java.beans` package.
With the classes of the `java.beans` package, jUPnP does not send any UPnP events.

For the `SwitchPower` class, again note the dual eventing for JavaBeans and UPnP:

<Tabs groupId="language">
<TabItem value="kotlin" label="Kotlin">

```kotlin
import org.jupnp.binding.annotations.*
import org.jupnp.internal.compat.java.beans.PropertyChangeSupport

@UpnpService(
    serviceId = UpnpServiceId("SwitchPower"),
    serviceType = UpnpServiceType(value = "SwitchPower", version = 1)
)
class SwitchPower {

    val propertyChangeSupport = PropertyChangeSupport(this)

    @UpnpStateVariable(defaultValue = "0", sendEvents = false)
    private var target = false

    @UpnpStateVariable(defaultValue = "0")
    private var status = false

    @UpnpAction
    fun setTarget(@UpnpInputArgument(name = "NewTargetValue") newTargetValue: Boolean) {
        val targetOldValue = target
        target = newTargetValue
        val statusOldValue = status
        status = newTargetValue

        // These have no effect on the UPnP monitoring but it's JavaBean compliant
        propertyChangeSupport.firePropertyChange("target", targetOldValue, target)
        propertyChangeSupport.firePropertyChange("status", statusOldValue, status)

        // This will send a UPnP event, it's the name of a state variable that sends events
        propertyChangeSupport.firePropertyChange("Status", statusOldValue, status)
    }

    @UpnpAction(out = [UpnpOutputArgument(name = "RetTargetValue")])
    fun getTarget(): Boolean = target

    @UpnpAction(out = [UpnpOutputArgument(name = "ResultStatus")])
    fun getStatus(): Boolean = status
}
```

</TabItem>
<TabItem value="java" label="Java">

```java
import org.jupnp.binding.annotations.*;
import org.jupnp.internal.compat.java.beans.PropertyChangeSupport;

@UpnpService(
    serviceId = @UpnpServiceId("SwitchPower"),
    serviceType = @UpnpServiceType(value = "SwitchPower", version = 1)
)
public class SwitchPower {

    private final PropertyChangeSupport propertyChangeSupport = new PropertyChangeSupport(this);

    @UpnpStateVariable(defaultValue = "0", sendEvents = false)
    private boolean target = false;

    @UpnpStateVariable(defaultValue = "0")
    private boolean status = false;

    public PropertyChangeSupport getPropertyChangeSupport() {
        return propertyChangeSupport;
    }

    @UpnpAction
    public void setTarget(@UpnpInputArgument(name = "NewTargetValue") boolean newTargetValue) {
        boolean targetOldValue = target;
        target = newTargetValue;
        boolean statusOldValue = status;
        status = newTargetValue;

        // These have no effect on the UPnP monitoring but it's JavaBean compliant
        propertyChangeSupport.firePropertyChange("target", targetOldValue, target);
        propertyChangeSupport.firePropertyChange("status", statusOldValue, status);

        // This will send a UPnP event, it's the name of a state variable that sends events
        propertyChangeSupport.firePropertyChange("Status", statusOldValue, status);
    }

    @UpnpAction(out = @UpnpOutputArgument(name = "RetTargetValue"))
    public boolean getTarget() {
        return target;
    }

    @UpnpAction(out = @UpnpOutputArgument(name = "ResultStatus"))
    public boolean getStatus() {
        return status;
    }
}
```

</TabItem>
</Tabs>

## Optimizing service behavior

The UPnP service consumes memory and CPU time while it is running.
Although this is typically not an issue on a regular machine, this might be a problem on an Android handset.
You can preserve memory and handset battery power if you disable certain features of the jUPnP UPnP service, or if you even pause and resume it when appropriate.

Furthermore, some Android handsets do not support multicast networking (HTC phones, for example), so you have to configure jUPnP accordingly on such a device and disable most of the UPnP discovery protocol.

### Tuning registry maintenance

There are several things going on in the background while the service is running.
First, there is the registry of the service and its maintenance thread.
If you are writing a control point, this background registry maintainer is going to renew your outbound GENA subscriptions with remote services periodically.
It will also expire and remove any discovered remote devices when they drop off the network without saying goodbye.
If you are providing a local service, your device announcements will be refreshed by the registry maintainer and inbound GENA subscriptions will be removed if they haven't been renewed in time.
Effectively, the registry maintainer prevents stale state on the UPnP network, so all participants have an up-to-date view of all other participants, and so on.

By default the registry maintainer will run every second and check if there is something to do (most of the time there is nothing to do, of course).
The default Android configuration however has a default sleep interval of three seconds, so it is already consuming less background CPU time - while your application might be exposed to somewhat outdated information.
You can further tune this setting by overriding the `getRegistryMaintenanceIntervalMillis()` in the `UpnpServiceConfiguration`.
On Android, you have to subclass the service implementation to provide a new configuration:

<Tabs groupId="language">
<TabItem value="kotlin" label="Kotlin">

```kotlin
class BrowserUpnpService : AndroidUpnpServiceImpl() {

    override fun createConfiguration(): UpnpServiceConfiguration =
        object : AndroidUpnpServiceConfiguration() {
            override fun getRegistryMaintenanceIntervalMillis() = 7000
        }
}
```

</TabItem>
<TabItem value="java" label="Java">

```java
public class BrowserUpnpService extends AndroidUpnpServiceImpl {
    @Override
    protected UpnpServiceConfiguration createConfiguration() {
        return new AndroidUpnpServiceConfiguration() {
            @Override
            public int getRegistryMaintenanceIntervalMillis() {
                return 7000;
            }
        };
    }
}
```

</TabItem>
</Tabs>

Don't forget to now configure `BrowserUpnpService` in your `AndroidManifest.xml` instead of the original implementation.
You also have to use this class when binding to the service in your activities instead of `AndroidUpnpServiceImpl`.

### Pausing and resuming registry maintenance

Another more effective but also more complex optimization is pausing and resuming the registry whenever your activities no longer need the UPnP service.
This is typically the case when an activity is no longer in the foreground (paused) or even no longer visible (stopped).
By default any activity state change has no impact on the state of the UPnP service unless you bind and unbind from and to the service in your activities lifecycle callbacks.

In addition to binding and unbinding from the service you can also pause its registry by calling `Registry#pause()` when your activity's `onPause()` or `onStop()` method is called.
You can then resume the background service maintenance (thread) with `Registry#resume()`, or check the status with `Registry#isPaused()`.

Please read the Javadoc of these methods for more details and what consequences pausing registry maintenance has on devices, services, and GENA subscriptions.
Depending on what your application does, this rather minor optimization might not be worth dealing with these effects.
On the other hand, your application should already be able to handle failed GENA subscription renewals, or disappearing remote devices!

### Configuring discovery

The most effective optimization is selective discovery of UPnP devices.
Although the UPnP service's network transport layer will keep running (threads are waiting and sockets are bound) in the background, this feature allows you to drop discovery messages selectively and quickly.

For example, if you are writing a control point, you can drop any received discovery message if it doesn't advertise the service you want to control - you are not interested in any other device.
On the other hand if you only *provide* devices and services, all discovery messages (except search messages for your services) can probably be dropped, you are not interested in any remote devices and their services at all.

Discovery messages are selected and potentially dropped by jUPnP as soon as the UDP datagram content is available, so no further parsing and processing is needed and CPU time/memory consumption is significantly reduced while you keep the UPnP service running even in the background on an Android handset.

To configure which services are supported by your control point application, override the configuration and provide an array of `ServiceType` instances:

<Tabs groupId="language">
<TabItem value="kotlin" label="Kotlin">

```kotlin
class BrowserUpnpService : AndroidUpnpServiceImpl() {

    override fun createConfiguration(): UpnpServiceConfiguration =
        object : AndroidUpnpServiceConfiguration() {
            override fun getExclusiveServiceTypes(): Array<ServiceType> =
                arrayOf(UDAServiceType("SwitchPower"))
        }
}
```

</TabItem>
<TabItem value="java" label="Java">

```java
public class BrowserUpnpService extends AndroidUpnpServiceImpl {
    @Override
    protected UpnpServiceConfiguration createConfiguration() {
        return new AndroidUpnpServiceConfiguration() {
            @Override
            public ServiceType[] getExclusiveServiceTypes() {
                return new ServiceType[]{
                    new UDAServiceType("SwitchPower")
                };
            }
        };
    }
}
```

</TabItem>
</Tabs>

This configuration will ignore any advertisement from any device that doesn't also advertise a *schemas-upnp-org:SwitchPower:1* service.
This is what our control point can handle, so we don't need anything else.
If instead you'd return an empty array (the default behavior), all services and devices will be discovered and no advertisements will be dropped.

If you are not writing a control point but a server application, you can return `null` in the `getExclusiveServiceTypes()` method.
This will disable discovery completely, now all device and service advertisements are dropped as soon as they are received.
