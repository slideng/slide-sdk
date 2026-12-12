pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
    plugins {
        id("com.android.library") version "8.7.3"
        id("com.vanniktech.maven.publish") version "0.34.0"
    }
}
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "slide-sdk"
include(":slide-core", ":slide-desktop", ":slide-android")