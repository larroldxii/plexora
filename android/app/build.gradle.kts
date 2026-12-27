import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
}

// Three apps come out of this. Built with -Pplexora.real (scripts/build-android.ps1 does) it's Plexora.
// With -Pplexora.old it's the same app under the id it had up to 0.5: Android takes a new id for another
// app, so this one is what the phones that have the old one update to, and it hands everything it has to
// the new one (Move.kt). Its signing key and version numbers go on from the app made with Tauri. Otherwise it's "Plexora Kotlin", to try things out beside it, signed with the key of the
// machine building it (PLEXORA_TEST_KEYSTORE) or Android's debug key.
val old = providers.gradleProperty("plexora.old").isPresent
val real = old || providers.gradleProperty("plexora.real").isPresent
val testKey: String? = providers.environmentVariable("PLEXORA_TEST_KEYSTORE").orNull

// Made by scripts/build-android.ps1 the first time. Updates have to be signed with the same key.
val signing = rootProject.file("../signing")
val realKey = Properties().apply { File(signing, "keystore.properties").takeIf { it.isFile }?.inputStream()?.use(::load) }

/** The version both Plexoras have, and its number as Tauri makes it. */
val realVersion = Regex(""""version"\s*:\s*"(\d+)\.(\d+)\.(\d+)"""").find(rootProject.file("../app/tauri.conf.json").readText())!!.groupValues.drop(1).map(String::toInt)

android {
    namespace = "com.plexora.app"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = if (old) "com.musichub.app" else if (real) "com.plexora.app" else "com.plexora.app.kotlin"
        minSdk = 26
        targetSdk = 37
        versionCode = if (real) realVersion.let { (major, minor, patch) -> major * 1_000_000 + minor * 1000 + patch } else 15
        versionName = if (real) realVersion.joinToString(".") else "0.13.0"
        resValue("string", "app_name", if (old) "Plexora (old)" else if (real) "Plexora" else "Plexora Kotlin")
        buildConfigField("boolean", "REAL", "$real")
        buildConfigField("boolean", "OLD", "$old")
        // The icon and the widget on the home screen are kept by these names, so the old app's stay.
        manifestPlaceholders["names"] = if (old) "com.musichub.app" else "com.plexora.app"
        manifestPlaceholders["launcher"] = if (old) "com.musichub.app.MainActivity" else "com.plexora.app.Launcher"
        manifestPlaceholders["old"] = "$old"
    }

    signingConfigs {
        if (real && realKey.containsKey("storeFile")) {
            create("real") {
                storeFile = File(signing, realKey.getProperty("storeFile"))
                storePassword = realKey.getProperty("password")
                keyAlias = realKey.getProperty("keyAlias")
                keyPassword = realKey.getProperty("password")
            }
        }
        if (testKey != null) {
            create("test") {
                storeFile = file(testKey)
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("real") ?: signingConfigs.findByName("test") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "3g"
            it.setForkEvery(1)
            it.maxParallelForks = 3
            // (what went wrong, and not only where, in the log on GitHub)
            it.testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            // Where to save pictures of the screens (ScreensTest); none are taken without it.
            it.systemProperty("plexora.screenshots", providers.gradleProperty("screenshots").getOrElse(""))
            providers.gradleProperty("robolectricRepo").orNull?.let { url -> it.systemProperty("robolectric.dependency.repo.url", url) }
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-session:1.11.2")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.2")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-gif:3.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
