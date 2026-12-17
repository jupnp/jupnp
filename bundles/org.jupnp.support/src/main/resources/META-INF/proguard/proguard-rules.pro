# region Upnp-Support
# These rules extend the rules of org.jupnp.android.

# The simple names of these classes are used as names of XML elements.
-keepnames class * extends org.jupnp.support.model.DIDLObject$Property
-keepnames class * extends org.jupnp.support.lastchange.EventedValue

# Nested classes only have a simple name when the class that contains them is kept.
-if class **$* extends org.jupnp.support.model.DIDLObject$Property
-keep class <1>
-if class org.jupnp.support.model.DIDLObject$Property$*$*
-keep class org.jupnp.support.model.DIDLObject$Property$<1>
-if class **$* extends org.jupnp.support.lastchange.EventedValue
-keep class <1>

# LastChangeParser creates the values with this constructor.
-keepclassmembers class * extends org.jupnp.support.lastchange.EventedValue {
    public <init>(java.util.Map$Entry[]);
}

# DLNAHeader and DLNAAttribute create their subclasses with the default constructor.
-keepclassmembers class * extends org.jupnp.support.model.dlna.message.header.DLNAHeader {
    <init>();
}
-keepclassmembers class * extends org.jupnp.support.model.dlna.DLNAAttribute {
    <init>();
}

# String-convertible types that are declared by the services are created with their String constructor.
-keepclassmembers class org.jupnp.support.model.ProtocolInfo {
    public <init>(java.lang.String);
}
-keepclassmembers class org.jupnp.support.model.ProtocolInfos {
    public <init>(java.lang.String);
}
-keepclassmembers class org.jupnp.model.ServiceReference {
    public <init>(java.lang.String);
}

# The services use these enums in annotations, which does not prevent that their values are removed.
-if @org.jupnp.binding.annotations.UpnpService class org.jupnp.support.**
-keep,allowobfuscation enum org.jupnp.support.model.* {
    public static **[] values();
}

# StateMachineBuilder creates a proxy for the state machine of an AVTransportService. The proxy creates the states that
# are listed in the @States annotation, and calls their methods by name.
-if @org.jupnp.util.statemachine.States interface *
-keep interface * extends org.jupnp.util.statemachine.StateMachine {
    <methods>;
}
-keepclassmembers class * extends org.jupnp.support.avtransport.impl.state.AbstractState {
    public <init>(...);
    public <methods>;
}
# endregion
