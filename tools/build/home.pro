# Shrink the Kotlin standard library only. Preserve the full home and
# receiver, including JNI entry points, callbacks and the offline test hooks.
-dontoptimize
-dontobfuscate
-keepattributes *
-keep class !kotlin.**,** { *; }
-keep class kotlin.Metadata { *; }
-keep class kotlin.jvm.internal.Reflection { *; }

# Compiler-only nullability annotations are absent from the Android runtime.
-dontwarn org.jetbrains.annotations.NotNull
-dontwarn org.jetbrains.annotations.Nullable
