# Huzro Legacy: R8 rules.

# Enum names are read back with valueOf() from saved data (RecordKind, Evidence, ActivationState, ...).
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep class id.huzro.core.** extends java.lang.Enum { *; }

-dontwarn kotlinx.**
-keepclassmembers class kotlin.Metadata { *; }

# Line numbers so error reports stay readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
