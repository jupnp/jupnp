# region Upnp
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Datatypes and CSV types read the Java type of their values from their generic superclass.
# R8 only keeps the generic signatures of classes that are matched by a keep rule.
-keep,allowshrinking,allowobfuscation class org.jupnp.model.types.AbstractDatatype
-keep,allowshrinking,allowobfuscation class * extends org.jupnp.model.types.AbstractDatatype
-keep,allowshrinking,allowobfuscation class org.jupnp.model.types.csv.CSV
-keep,allowshrinking,allowobfuscation class * extends org.jupnp.model.types.csv.CSV

# SOAPActionProcessorImpl looks up by name if a subclass overrides this method.
-keepclassmembers class * extends org.jupnp.transport.impl.SOAPActionProcessorImpl {
    ** findActionArgumentNode(java.util.List, org.jupnp.model.meta.ActionArgument);
}

# When optimization is enabled, it is essential to preserve the annotations.
-keep @interface org.jupnp.binding.annotations.**

# Uncertain about the reason for the removal of annotations.
# These lines are used to preserve the names of classes, which in turn keeps the annotations intact.
# Since we create the UpnpService via AnnotationLocalServiceBinder.read(Class<?>), it is safe to allow shrinking.
-keepnames @org.jupnp.binding.annotations.UpnpService class **

-keepclassmembers @org.jupnp.binding.annotations.UpnpService class ** {
    public <init>(...);
    @org.jupnp.binding.annotations.UpnpStateVariable <fields>;
    @org.jupnp.binding.annotations.UpnpAction <methods>;
    public <methods>;
    public <fields>;
}

# The annotation is inherited, but the rules above only match classes that declare it.
-keepclassmembers class * extends @org.jupnp.binding.annotations.UpnpService ** {
    public <init>(...);
    @org.jupnp.binding.annotations.UpnpStateVariable <fields>;
    @org.jupnp.binding.annotations.UpnpAction <methods>;
    public <methods>;
    public <fields>;
}

# The fields of state variables that are declared on the class, or on one of its superclasses, are looked up by name.
-keepclassmembers @org.jupnp.binding.annotations.UpnpStateVariables class ** {
    <fields>;
}
-keepclassmembers class * extends @org.jupnp.binding.annotations.UpnpStateVariables ** {
    <fields>;
}

# The getters of objects that are returned by actions are looked up with the names in @UpnpOutputArgument.
-if class * {
    @org.jupnp.binding.annotations.UpnpAction *** *(...);
}
-keep class <2> {
    public *** get*();
    public *** is*();
}

# String-convertible types of state variables are created with their String constructor.
-if class * {
    @org.jupnp.binding.annotations.UpnpStateVariable *** *;
}
-keepclassmembers class <2> {
    public <init>(java.lang.String);
}

# These are only used in annotations, which does not prevent that their members are removed.
-keep,allowobfuscation class * implements org.jupnp.binding.AllowedValueProvider {
    <init>();
}
-keep,allowobfuscation class * implements org.jupnp.binding.AllowedValueRangeProvider {
    <init>();
}

-dontwarn org.osgi.service.component.annotations.Component
-dontwarn org.osgi.service.metatype.annotations.Designate
# endregion
