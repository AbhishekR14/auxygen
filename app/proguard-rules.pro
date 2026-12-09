# JNI entry points are looked up by name from native code.
-keepclasseswithmembernames class * { native <methods>; }
-keep class com.auxygen.dj.engine.EngineBridge { *; }
