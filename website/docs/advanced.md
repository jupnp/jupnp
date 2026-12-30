---
sidebar_position: 7
---

# Advanced options

## Custom client/server information

Sometimes your service has to implement different procedures depending on the client who makes the action request, or you want to send a request with some identifying information about your client.

### Adding extra request headers

By default, jUPnP will add all necessary headers to all outbound request messages.
For HTTP-based messages such as descriptor retrieval, action invocation, and GENA messages, the `User-Agent` HTTP header will be set to a default value, obtained from your `StreamClientConfiguration`.

You can override this behavior for descriptor retrieval and GENA subscription messages with a custom configuration.
For example, this configuration will send extra HTTP headers when device and service descriptors have to be retrieved for a particular UDN:

```java
UpnpService upnpService = new UpnpServiceImpl(
    new DefaultUpnpServiceConfiguration() {
        @Override
        public UpnpHeaders getDescriptorRetrievalHeaders(RemoteDeviceIdentity identity) {
            if (identity.getUdn().getIdentifierString().equals("aa-bb-cc-dd-ee-ff")) {
                UpnpHeaders headers = new UpnpHeaders();
                headers.add(UpnpHeader.Type.USER_AGENT.getHttpName(), "MyCustom/Agent");
                headers.add("X-Custom-Header", "foo");
                return headers;
            }
            return null;
        }
    }
);
```

For GENA subscription, renewal, and unsubscribe messages, you can set extra headers depending on the service you are subscribing to:

```java
UpnpService upnpService = new UpnpServiceImpl(
    new DefaultUpnpServiceConfiguration() {
        @Override
        public UpnpHeaders getEventSubscriptionHeaders(RemoteService service) {
            if (service.getServiceType().implementsVersion(new UDAServiceType("Foo", 1))) {
                UpnpHeaders headers = new UpnpHeaders();
                headers.add("X-Custom-Header", "bar");
                return headers;
            }
            return null;
        }
    }
);
```

For action invocations to remote services, you can set custom headers when constructing the `ActionInvocation`:

```java
UpnpHeaders extraHeaders = new UpnpHeaders();
extraHeaders.add(UpnpHeader.Type.USER_AGENT.getHttpName(), "MyCustom/Agent");
extraHeaders.add("X-Custom-Header", "foo");

ActionInvocation actionInvocation = new ActionInvocation(action, new ClientInfo(extraHeaders));
```

Any of these settings only affect outbound request messages! Any outbound response to a remote request will have only headers required by the UPnP protocols.
See the next section on how to customize response headers for remote action requests.

Very rarely you have to customize SSDP (MSEARCH and its response) messages.
First, subclass the default `ProtocolFactoryImpl` and override the instantiation of the protocols as necessary.
For example, override `createSendingSearch()` and return your own instance of the `SendingSearch` protocol.
Next, override `prepareOutgoingSearchRequest(OutgoingSearchRequest)` of the `SendingSearch` protocol and modify the message.
The same procedure can be applied to customize search responses with the `ReceivingSearch` protocol.

### Accessing remote client information

Theoretically, your service implementation should work with any client, as UPnP is supposed to provide a compatibility layer.
In practice, this never works as no UPnP client and server is fully compatible with the specifications (except jUPnP, of course).

If your action method has a last (or only parameter) of type `RemoteClientInfo`, jUPnP will provide details about the control point calling your service:

```java
@UpnpAction
public void setTarget(@UpnpInputArgument(name = "NewTargetValue") boolean newTargetValue,
        RemoteClientInfo clientInfo) {
    power = newTargetValue;
    System.out.println("Switch is: " + power);

    if (clientInfo != null) {
        System.out.println("Client's address is: " + clientInfo.getRemoteAddress());
        System.out.println("Received message on: " + clientInfo.getLocalAddress());
        System.out.println("Client's user agent is: " + clientInfo.getRequestUserAgent());
        System.out.println(
                "Client's custom header is: " + clientInfo.getRequestHeaders().getFirstHeader("X-MY-HEADER"));

        // Return some extra headers in the response
        clientInfo.getExtraResponseHeaders().add("X-MY-HEADER", "foobar");
    }
}
```

The `RemoteClientInfo` argument will only be available when this action method is processing a remote client call, an `ActionInvocation` executed by the local UPnP stack on a local service does not have remote client information and the argument will be `null`.

A client's remote and local address might be `null` if the jUPnP transport layer was not able to obtain the connection's address.

You can set extra response headers on the `RemoteClientInfo`, which will be returned to the client with the response of your UPnP action.
There is also a `setResponseUserAgent()` method for your convenience.

The `RemoteClientInfo` is also useful if you have to deal with potentially long-running actions.

## Long-running actions

An action of a service might take a long time to complete and consume resources.
For example, if your service has to process significant amounts of data, you might want to stop processing when the client calling your action is actually no longer connected.
On the client side, you might want to give your users the option to interrupt and abort action requests if the service takes too long to respond.
These are two distinct issues, and we'll first look at it from the client's perspective.

### Cancelling an action invocation

You call actions of services with the `ControlPoint#execute(myCallback)` method.
So far you probably haven't considered the optional return value of this method, a `Future` which can be used to cancel the invocation:

```java
Future future = upnpService.getControlPoint().execute(setTargetCallback);
Thread.sleep(500);
future.cancel(true);
```

Here we are calling the `SetTarget` action of a *SwitchPower:1* service, and after waiting a (short) time period, we cancel the request.
What happens now depends on the invocation and what service you are calling.
If it's a local service, and no network access is needed, the thread calling the local service (method) will simply be interrupted.
If you are calling a remote service, jUPnP will abort the HTTP request to the server.

Most likely you want to handle this explicit cancellation of an action call in your action invocation callback, so you can present the result to your user.
Override the `failure()` method to handle the interruption:

```java
ActionCallback setTargetCallback = new ActionCallback(setTargetInvocation) {
    @Override
    public void success(ActionInvocation invocation) {
        // Will not be called if invocation has been cancelled
    }

    @Override
    public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
        if (invocation.getFailure() instanceof ActionCancelledException) {
            // Handle the cancellation here...
        }
    }
};
```

A special exception type is provided if the action call was indeed cancelled.

Several important issues have to be considered when you try to cancel action calls to remote services:

There is no guarantee that the server will actually stop processing your request.
When the client closes the connection, the server doesn't get notified.
The server will complete the action call and only fail when trying to return the response to the client on the closed connection.
Most UPnP servers, including jUPnP with its bundled transports, do not detect a dropped client connection while they process an action.

The HTTP clients of the bundled transports support interruption of requests:

| **Transport**                                                              | **Supports Interruption?** |
|----------------------------------------------------------------------------|:--------------------------:|
| `org.jupnp.transport.jetty9.Jetty9StreamClientImpl` (Jetty 9.4 transport)  |             YES            |
| `org.jupnp.transport.jetty12.Jetty12StreamClientImpl` (Jetty 12 transport) |             YES            |

If you use your own `StreamClient` that does not support cancellation, there is no error when you abort an action invocation, the client silently ignores the interruption and continues waiting for the server to respond.

### Reacting to cancellation on the server

By default, an action method of your service will run until it completes, it either returns or throws an exception.
If you have to perform long-running tasks in a service, your action method can avoid doing unnecessary work by checking if processing should continue.
Think about processing in batches: You work for a while, then you check if you should continue, then you work some more, check again, and so on.

There are two checks you have to perform:

* If a local control point called your service, and meanwhile cancelled the action call, the thread running your action method will have its interruption flag set.
  When you see this flag you can stop processing, as any result of your action method will be ignored anyway.
* If a remote control point called your service, it might have dropped the connection while you were processing data to return.
  The `isRequestCancelled()` method of the optional `RemoteClientInfo` asks the server transport if the connection is still open, see [this section](#accessing-remote-client-information).

These checks look as follows in your service method:

```java
@UpnpAction
public void setTarget(@UpnpInputArgument(name = "NewTargetValue") boolean newTargetValue,
        RemoteClientInfo remoteClientInfo) throws InterruptedException {
    boolean interrupted = false;
    while (!interrupted) {
        // Do some long-running work and periodically test if you should continue...

        // ... for local service invocation
        if (Thread.interrupted()) {
            interrupted = true;
        }

        // ... for remote service invocation
        if (remoteClientInfo != null && remoteClientInfo.isRequestCancelled()) {
            interrupted = true;
        }
    }
    throw new InterruptedException("Execution interrupted");
}
```

You abort processing by throwing an `InterruptedException`, jUPnP will do the rest.

:::note

The bundled Jetty 9.4 and Jetty 12 transports do not detect that a remote client closed its connection while your action method is running.
With these transports, `isRequestCancelled()` usually returns `false`, so also limit the duration of your action in another way, for example with a maximum processing time.
To detect closed connections, you need a server transport with a `Connection` that checks this in its `isOpen()` method.

:::

## Switching XML descriptor binders

UPnP utilizes XML documents to transport device and service information between the provider and any control points.
These XML documents have to be parsed by jUPnP to produce the `Device` model, and of course generated from a `Device` model.
The same approach is used for the `Service` model.
This parsing, generating, and binding is the job of the `org.jupnp.binding.xml.DeviceDescriptorBinder` and the `org.jupnp.binding.xml.ServiceDescriptorBinder`.

The following implementations are bundled with jUPnP Core for device descriptor binding:

<dl>
    <dt>`org.jupnp.binding.xml.UDA10DeviceDescriptorBinderImpl` (default)</dt>
    <dd>
        This implementation reads and writes UDA 1.0 descriptor XML with the JAXP-provided DOM API of the JDK.
        You do not need any additional libraries to use this binder.
        Use this binder to validate strict specification compliance of your applications.
    </dd>
    <dt>`org.jupnp.binding.xml.UDA10DeviceDescriptorBinderSAXImpl`</dt>
    <dd>
        This implementation reads and writes UDA 1.0 descriptor XML with the JAXP-provided SAX API, you don't have to install additional libraries to use it.
        This binder may consume less memory when
        reading XML descriptors and perform better than the DOM-based parser.
        In practice, the difference is usually insignificant, even on very slow machines.
    </dd>
    <dt>`org.jupnp.binding.xml.RecoveringUDA10DeviceDescriptorBinderImpl`</dt>
    <dd>
        This implementation extends `UDA10DeviceDescriptorBinderImpl` and tries to recover from parsing failures, and works around known problems of other UPnP stacks.
        This is the binder you want for best interoperability in real-world UPnP applications.
        Furthermore, you can override the `handleInvalidDescriptor()` and `handleInvalidDevice()` methods to customize error handling, or if you want to repair invalid device information manually.
        It is the default binder for `AndroidUpnpServiceConfiguration`.
    </dd>
</dl>

The following implementations are bundled with jUPnP Core for service descriptor binding:

<dl>
    <dt>`org.jupnp.binding.xml.UDA10ServiceDescriptorBinderImpl` (default)</dt>
    <dd>
        This implementation reads and writes UDA 1.0 descriptor XML with the JAXP-provided DOM API of the JDK.
        You do not need any additional libraries to use this binder.
        Use this binder to validate strict specification compliance of your applications.
    </dd>
    <dt>`org.jupnp.binding.xml.UDA10ServiceDescriptorBinderSAXImpl`</dt>
    <dd>
        This implementation reads and writes UDA 1.0 descriptor XML with the JAXP-provided SAX API, you don't have to install additional libraries to use it.
        This binder may consume less memory when reading XML descriptors and perform better than the DOM-based parser.
        In practice, the difference is usually insignificant, even on very slow machines.
        It is the default binder for `AndroidUpnpServiceConfiguration`.
    </dd>
    <dt>`org.jupnp.binding.xml.RecoveringUDA10ServiceDescriptorBinderImpl`</dt>
    <dd>
        This implementation extends `UDA10ServiceDescriptorBinderImpl`, corrects wrong namespaces, and ignores services that are not correctly declared.
    </dd>
    <dt>`org.jupnp.binding.xml.RecoveringUDA10ServiceDescriptorBinderSAXImpl`</dt>
    <dd>
        This implementation extends `UDA10ServiceDescriptorBinderSAXImpl`, corrects known errors in the descriptors of real devices, and ignores services that are not correctly declared.
    </dd>
</dl>

The `OSGiUpnpServiceConfiguration` uses the `RecoveringUDA10DeviceDescriptorBinderImpl` and the `RecoveringUDA10ServiceDescriptorBinderSAXImpl` by default.

You can switch descriptor binders by overriding the `UpnpServiceConfiguration`:

```java
UpnpService upnpService = new UpnpServiceImpl(
    new DefaultUpnpServiceConfiguration() {
        @Override
        public DeviceDescriptorBinder getDeviceDescriptorBinderUDA10() {
            // Recommended for best interoperability with broken UPnP stacks!
            return new RecoveringUDA10DeviceDescriptorBinderImpl();
        }
    
        @Override
        public ServiceDescriptorBinder getServiceDescriptorBinderUDA10() {
            return new RecoveringUDA10ServiceDescriptorBinderSAXImpl();
        }
    }
);
```

Performance problems with UPnP discovery are usually caused by too many XML descriptors, not by their size.
This is inherent in the bad design of UPnP; each device may expose many individual service descriptors, and jUPnP will always retrieve all device metadata.
The HTTP requests necessary to retrieve dozens of descriptor files usually outweighs the cost of parsing each.

Note that binders are only used for device and service descriptors, not for UPnP action and event message processing.

## Customizing XML processors

All control and event UPnP messages have an XML payload, and the control messages are even wrapped in SOAP envelopes.
Handling XML for control and eventing is encapsulated in the jUPnP transport layer, with an extensible service provider interface:

<dl>
    <dt>`org.jupnp.transport.spi.SOAPActionProcessor`</dt>
    <dd>
        This processor reads and writes UPnP SOAP messages and transforms them from/to `ActionInvocation` data.
        The protocol layer, on top of the transport layer, handles `ActionInvocation` only.
    </dd>
    <dt>`org.jupnp.transport.spi.GENAEventProcessor`</dt>
    <dd>
        This processor reads and writes UPnP GENA event messages and transforms them from/to a `List<StateVariableValue>`.
    </dd>
</dl>

jUPnP Core contains the implementations `org.jupnp.transport.impl.SOAPActionProcessorImpl` and `org.jupnp.transport.impl.GENAEventProcessorImpl`.
They read and write XML with the JAXP-provided DOM API, you do not need any additional libraries to use them.

These processors produce an error when a message violates the UPnP specification, which can cause problems with devices and control points that send such messages.
If your application has to support them, extend the processors and correct the message before it is processed.
For example, this configuration removes the characters that a device sends before the XML of an action response:

```java
UpnpService upnpService = new UpnpServiceImpl(
    new DefaultUpnpServiceConfiguration() {
        @Override
        protected SOAPActionProcessor createSOAPActionProcessor() {
            return new SOAPActionProcessorImpl() {
                @Override
                public void readBody(ActionResponseMessage responseMessage, ActionInvocation actionInvocation)
                        throws UnsupportedDataException {
                    String body = responseMessage.getBodyString();
                    int start = body == null ? -1 : body.indexOf('<');
                    if (start > 0) {
                        responseMessage.setBody(body.substring(start));
                    }
                    super.readBody(responseMessage, actionInvocation);
                }
            };
        }
    }
);
```

Override `createGENAEventProcessor()` to do the same for event messages.

## Solving discovery problems

Device discovery in UPnP is the job of SSDP, the Simple Service Discovery Protocol.
Of course, this protocol is not simple at all and many device manufacturers and UPnP stacks get it wrong.
jUPnP has some extra settings to deal with such environments; if you want best interoperability for your application, you have to read the following sections.

### Maximum age of remote devices

If you are writing a control point and remote devices seem to randomly disappear from your `Registry`, you are probably dealing with a remote device that doesn't send regular alive NOTIFY heartbeats through multicast.
Or, your control point runs on a device that doesn't properly receive multicast messages.
(Android devices from HTC are known to have this issue.)

jUPnP will usually expire remote devices once their initially advertised "maximum age"
has been reached and there was no ALIVE message to refresh the advertisement.
You can change this behavior with `UpnpServiceConfiguration`:

```java
UpnpService upnpService = new UpnpServiceImpl(
    new DefaultUpnpServiceConfiguration() {
        @Override
        public Integer getRemoteDeviceMaxAgeSeconds() {
            return 0;
        }
    }
);
```

If you return zero maximum age, all remote devices will forever stay in your `Registry` once they have been discovered, jUPnP will not expire them.
You have to manually remove them from the `Registry` if you know they are gone (e.g. once an action request fails with "no response").

Alternatively, you can return the number of seconds jUPnP should keep a remote device in the `Registry`, ignoring the device's advertised maximum age.

### Alive messages at regular intervals

Some control points have difficulties with M-SEARCH responses.
They search for your device, then can't process the (specification-compliant) response made by jUPnP and therefore don't discover your device when they search.
However, such control points typically have no problem with alive NOTIFY messages, only with search responses.

The solution then is to repeat alive NOTIFY messages for all your local devices on the network very frequently, let's say every 5 seconds:

```java
UpnpService upnpService = new UpnpServiceImpl(
    new DefaultUpnpServiceConfiguration() {
        @Override
        public int getAliveIntervalMillis() {
            return 5000;
        }
    }
);
```

By default this method returns `0`, disabling alive message flooding and relying on the regular triggering of local device advertisements (which depends on the maximum age of each `LocalDeviceIdentity`).

If you return a non-zero value, jUPnP will send alive NOTIFY messages repeatedly with the given interval, and remote control points should be able to discover your device within that period.
The downside is of course more traffic on your network.

### Using discovery options for local devices

If you create a `LocalDevice` that you don't want to announce to remote control points, add it to the `Registry` with `addDevice(localDevice, new DiscoveryOptions(false))`.

The `DiscoveryOptions` class offers several parameters to influence how jUPnP handles device discovery.

With disabled advertising, jUPnP will then not send *any* NOTIFY messages for a device and not respond to searches for it; you can enable advertisement again with `Registry#setDiscoveryOptions(UDN, null)`, or by providing different options.

Note that remote control points will still be able to discover your device if they know your device descriptor URL.
They will also be able to call actions and subscribe to services.
This is not a switch to make a `LocalDevice` "private", it only disables discovery.

A rarely used setting of `DiscoveryOptions` is `byeByeBeforeFirstAlive`:
If enabled, jUPnP will send a byebye NOTIFY message before sending the first alive NOTIFY message.
This happens only once, when a `LocalDevice` is added to the `Registry`, and it wasn't registered before.

### Manual advertisement of local devices

You can force immediate advertisement of all registered `LocalDevice`s with `Registry#advertiseLocalDevices()`.
Note that no announcements will be made for any device with disabled advertising (see previous section).

## Limiting the number of devices and subscriptions

jUPnP keeps all discovered devices in the `Registry`.
You can change how many remote devices and event subscriptions it accepts with the `UpnpServiceConfiguration`, for example to use less memory on a small system:

```java
UpnpService upnpService = new UpnpServiceImpl(
    new DefaultUpnpServiceConfiguration() {
        @Override
        public int getRemoteDeviceMaxCount() {
            return 100; // Remote root devices, 1000 by default
        }

        @Override
        public long getRemoteDescriptorsMaxSize() {
            return 8 * 1024 * 1024; // Size of the descriptors of all remote devices
        }

        @Override
        public int getLocalSubscriptionMaxCount() {
            return 50; // Event subscriptions on local services, 1000 by default
        }
    }
);
```

By default, the maximum size of all descriptors is 1/16 of the maximum heap size, but at least 16 MiB and at most 256 MiB.
When a limit is reached, further devices or subscriptions are not accepted until others expire or are removed.

## Configuring network transports

jUPnP has to accept and make HTTP requests to implement UPnP discovery, action processing, and GENA eventing.
This is the job of the `StreamServer` and `StreamClient` implementations, working together with the `Router` as the jUPnP network transport layer.

The transport implementations are not part of the jUPnP core library, they are provided by separate transport artifacts.
Exactly one transport artifact should be on your classpath, it is discovered automatically by the `TransportConfigurationProvider`.
The following transport artifacts are available:

<dl>
    <dt>`org.jupnp:org.jupnp.transport.jetty9`</dt>
    <dd>
        This implementation is based on the *Jetty 9.4* HTTP client and server (`org.jupnp.transport.jetty9.Jetty9StreamClientImpl`, `org.jupnp.transport.javax.servlet.ServletStreamServerImpl` with `org.jupnp.transport.jetty9.Jetty9ServletContainer`).
        The server side is based on the standard *Servlet 3.1* API, provided by the separate `org.jupnp:org.jupnp.transport.javax.servlet` artifact (a transitive dependency of this one).
        It requires a `ServletContainerAdapter` to integrate with the servlet container, the bundled `Jetty9ServletContainer` is such an adapter for a standalone *Jetty 9.4* server.
        For other containers, write your own adapter and provide it to the `ServletStreamServerConfigurationImpl`.
        This implementation runs on Java 11 or newer and works in any environment, including Android.
        It is the transport used by `AndroidUpnpServiceConfiguration`.
    </dd>
    <dt>`org.jupnp:org.jupnp.transport.jetty12`</dt>
    <dd>
        This implementation is based on the *Jetty 12.1* HTTP client and the Jetty 12 core server API (`org.jupnp.transport.jetty12.Jetty12StreamClientImpl`, `org.jupnp.transport.jetty12.Jetty12StreamServerImpl`), it does not require any servlet API.
        It requires *Java 17* or newer.
    </dd>
</dl>

Each `StreamClient` and `StreamServer` implementation is paired with an implementation of `StreamClientConfiguration` and `StreamServerConfiguration`.
This is how you override the jUPnP network transport configuration:

```java
...
public class MyUpnpServiceConfiguration extends DefaultUpnpServiceConfiguration {

    // One servlet container, and thus one Jetty server, for this UPnP stack
    private final org.jupnp.transport.jetty9.Jetty9ServletContainer servletContainer =
        new org.jupnp.transport.jetty9.Jetty9ServletContainer();

    @Override
    protected Namespace createNamespace() {
        return new Namespace("/upnp"); // This will be the servlet context path
    }

    @Override
    public StreamClient createStreamClient() {
        return new org.jupnp.transport.jetty9.Jetty9StreamClientImpl(
            new org.jupnp.transport.jetty9.Jetty9StreamClientConfigurationImpl(
                getStreamClientExecutorService()
            )
        );
    }

    @Override
    public StreamServer createStreamServer(NetworkAddressFactory networkAddressFactory) {
        return new org.jupnp.transport.javax.servlet.ServletStreamServerImpl(
            new org.jupnp.transport.javax.servlet.ServletStreamServerConfigurationImpl(
                servletContainer,
                networkAddressFactory.getStreamListenPort()
            )
        );
    }

}
```

The above configuration will use the Jetty client and the Jetty servlet container.
Always use `getStreamClientExecutorService()` for the client.
The `getSyncProtocolExecutorService()` has a limited number of threads, which can all be waiting for responses that the client can't process without a free thread.

The `Jetty9ServletContainer` adapter is managing a standalone server, it is started and stopped when jUPnP starts and stops the UPnP stack.
An adapter serves a single UPnP stack: all its connectors hand their requests to the stack that registered its servlet first.
Do not share an adapter, such as the process-wide `Jetty9ServletContainer.INSTANCE`, between several `UpnpService` instances running at once.
If you have to run jUPnP with an existing, external servlet container, provide a custom adapter.
For containers that use the `jakarta.servlet` API, there are equivalent classes in the `org.jupnp:org.jupnp.transport.jakarta.servlet` artifact, which requires Java 17.

### Transports in OSGi

In an OSGi framework, the `OSGiUpnpServiceConfiguration` obtains the transport with Declarative Services.
Install exactly one transport bundle with its dependencies, jUPnP is not started without a transport.

By default the transport opens its own port for the HTTP server.
Install one of these bundles to use the HTTP server of the OSGi framework instead:

<dl>
    <dt>`org.jupnp:org.jupnp.transport.javax.httpservice`</dt>
    <dd>
        Uses the classic OSGi `HttpService`, which is provided by Pax Web 8, for example.
        It also needs the `org.jupnp.transport.javax.servlet` bundle.
    </dd>
    <dt>`org.jupnp:org.jupnp.transport.jakarta.whiteboard`</dt>
    <dd>
        Uses the OSGi Jakarta HTTP Whiteboard, which is provided by Pax Web 11, for example.
        It also needs the `org.jupnp.transport.jakarta.servlet` bundle, and requires Java 17.
    </dd>
</dl>

Install at most one of them.

The HTTP server of the OSGi framework listens on its own addresses, usually on all addresses of the host.
jUPnP only answers requests received on an address it uses itself, and responds with the status `404` to others, including requests to `localhost`.
If a reverse proxy on another address forwards the requests, configure its port with the `httpProxyPort` property, requests are then accepted on all addresses.
A port in the `callbackURI` property has the same effect.
