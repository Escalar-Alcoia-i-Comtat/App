rootProject.name = "EscalarAlcoiaiComtat"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()

        // Zoomable Snapshot Builds
        maven("https://s01.oss.sonatype.org/content/repositories/snapshots")
    }
}

include(":android")
include(":composeApp")