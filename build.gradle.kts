buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        // Override AGP 8.10.1's bundled R8 (8.10.21) for Kotlin 2.4.x metadata support
        classpath("com.android.tools:r8:9.1.57")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
