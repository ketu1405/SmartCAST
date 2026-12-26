# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.smartcast.protocol.**$$serializer { *; }
-keepclassmembers class com.smartcast.protocol.** { *** Companion; }

# Ktor CIO
-dontwarn io.ktor.**

# Media3 / ExoPlayer
-keep class androidx.media3.** { *; }
