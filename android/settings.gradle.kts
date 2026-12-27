pluginManagement {
    repositories {
        google()
        // Google's mirror of Maven Central, which turns GitHub's machines away now and then (429).
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "plexora-android"
include(":core", ":app")
