# Rules the library dependencies do not carry themselves.

# kotlinx-serialization generates a serializer per @Serializable class and reaches it by
# reflection, so shrinking it away fails at runtime rather than at build time. These are the
# rules the library documents; scoped to this app's classes where a wildcard would keep too much.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class dev.siga.**$$serializer { *; }
-keepclassmembers class dev.siga.** {
    *** Companion;
}
-keepclasseswithmembers class dev.siga.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# ML Kit hands back classes whose names are only reached through its own registry.
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**

# ONNX Runtime's native side looks these classes up by name through JNI (`GetMethodID` on the
# value classes while converting an output tensor). Shrunk away or renamed, the first `run()` dies
# with "JNI DETECTED ERROR IN APPLICATION: java_class == null" and a SIGABRT, not a Java
# exception, so nothing in the app can catch it. The whole package is kept: the native code reaches
# any of it, and it is small next to the model.
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
