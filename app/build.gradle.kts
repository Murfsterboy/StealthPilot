plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.stealthpilot"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.stealthpilot"
        // Android 11+: needed for on-phone Wireless Debugging (Shizuku) and the
        // `cmd connectivity airplane-mode` shell command.
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    // A fixed key so each new build installs over the previous one
    // (personal app; not intended for Play Store distribution).
    signingConfigs {
        create("shared") {
            storeFile = file("stealthpilot.keystore")
            storePassword = "android"
            keyAlias = "stealthpilot"
            keyPassword = "android"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("shared")
        }
        getByName("release") {
            // Left unshrunk: Shizuku starts ShellService by class name in another process.
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
