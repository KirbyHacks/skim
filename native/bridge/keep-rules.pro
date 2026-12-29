# Keep the JNI entry point names stable when Kotlin is minified by R8.
-keepclasseswithmembernames class dev.rlow.slipstream.bridge.NativeCore {
    native <methods>;
}
