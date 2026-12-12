plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.lookup.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lookup.app"
        minSdk = 24
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    signingConfigs {
        // A fixed key kept in the repo so each new APK installs over the last one.
        // It is only for sideloading; use a private key before publishing to Play.
        create("shared") {
            storeFile = file("lookup.keystore")
            storePassword = "lookup123"
            keyAlias = "lookup"
            keyPassword = "lookup123"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
        debug {
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    // "standard" is the APK everyone installs. It has no accessibility service, because
    // Google Play Protect blocks sideloaded apps that declare one (on many phones in India).
    // "tap" adds the optional tap-any-word mode; it may be blocked by Play Protect.
    flavorDimensions += "mode"
    productFlavors {
        create("standard") { dimension = "mode" }
        create("tap") { dimension = "mode" }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
