# Keep kotlinx.serialization serializers & polymorphic protocol DTOs
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.smartcast.protocol.**$$serializer { *; }
-keepclassmembers class com.smartcast.protocol.** { *** Companion; }
-keep class com.smartcast.protocol.** { *; }

# Keep Google Cast OptionsProvider referenced by class name in AndroidManifest.xml
-keep class com.smartcast.mobile.cast.SmartCastOptionsProvider { *; }

# Ktor CIO & SLF4J
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
-dontwarn kotlinx.serialization.**
