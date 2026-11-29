# Huzro: R8 rules (shrink + obfuscate). The ban on decompiling is stated in the Terms.

# Shizuku is called via reflection (newProcess): do not rename or remove.
-keep class rikka.shizuku.** { *; }
-keep interface rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**

# Components referenced by the manifest are kept by R8 automatically; this is an extra safeguard.
-keep class id.huzro.app.HuzroApp { *; }

# OkHttp / Okio (optional compile-time dependencies)
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# ML Kit text recognition
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.**

# Java-WebSocket
-dontwarn org.java_websocket.**

# Kotlin
-dontwarn kotlinx.**
-keepclassmembers class kotlin.Metadata { *; }

# Keep enum names (used by valueOf from prefs/JSON: ActionKind, Zone, Autonomy, etc.).
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Line numbers so error reports stay readable for the owner.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# snakeyaml (call-config.yaml parser) references java.beans.*, which does not exist on Android
-dontwarn java.beans.**
-dontwarn org.yaml.snakeyaml.**
-keep class org.yaml.snakeyaml.** { *; }

# Core enums are read with valueOf(name) when loading twin/approval logs from disk, so constant names must stay intact.
-keep class id.huzro.core.** extends java.lang.Enum { *; }

# Health Connect (records are accessed via KClass/reflection)
-keep class androidx.health.connect.client.records.** { *; }
-keep class androidx.health.connect.client.permission.** { *; }
-dontwarn androidx.health.connect.client.**
