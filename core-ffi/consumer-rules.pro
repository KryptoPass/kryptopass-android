# UniFFI bindings call into the native library through JNA, which finds
# classes and fields by reflection.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class org.kryptopass.core.ffi.** { *; }
-dontwarn java.awt.**
