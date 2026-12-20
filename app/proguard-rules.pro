# gomobile / libbox bindings are reached through JNI - keep everything in them.
-keep class io.nekohasekai.libbox.** { *; }
-keep class go.** { *; }
-keepclassmembers class * {
    native <methods>;
}
-keep class ir.rahgozar.vpn.service.** { *; }
