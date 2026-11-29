# Nuckelavee — aturan R8 (perkecil + obfuscate). Larangan dekompilasi tercantum di S&K.

# Shizuku dipanggil lewat refleksi (newProcess) → jangan diubah/dibuang.
-keep class rikka.shizuku.** { *; }
-keep interface rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**

# Komponen yang dirujuk manifest sudah otomatis di-keep oleh R8; ini pengaman tambahan.
-keep class id.nuckelavee.app.NuckelaveeApp { *; }

# OkHttp / Okio (dependensi opsional saat kompilasi)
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

# Pertahankan nama enum (dipakai valueOf dari prefs/JSON: ActionKind, Zone, Autonomy, dll).
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Baris nomor untuk laporan galat yang masih bisa dibaca pemilik.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# snakeyaml (parser call-config.yaml) merujuk java.beans.* yang tidak ada di Android
-dontwarn java.beans.**
-dontwarn org.yaml.snakeyaml.**
-keep class org.yaml.snakeyaml.** { *; }

# Enum core dipakai valueOf(nama) saat baca log twin/approval dari disk → nama konstanta harus utuh.
-keep class id.nuckelavee.core.** extends java.lang.Enum { *; }

# Health Connect (records diakses lewat KClass/refleksi)
-keep class androidx.health.connect.client.records.** { *; }
-keep class androidx.health.connect.client.permission.** { *; }
-dontwarn androidx.health.connect.client.**
