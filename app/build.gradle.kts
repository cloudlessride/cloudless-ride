// AGP 9 compiles Kotlin itself ("built-in Kotlin"), no separate Kotlin plugin needed.
plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.zeevdor.openbikeride"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.zeevdor.openbikeride"
        minSdk = 34          // Android 14+: Health Connect is part of the system
        targetSdk = 37       // Android 17
        versionCode = 24
        versionName = "0.15"
    }
    buildTypes {
        release {
            // Smallest app: strip unused code and resources.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Signed with the debug key so it installs straight from Android Studio.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// No libraries: Bluetooth, GPS, barometer and Health Connect are all used
// directly from Android itself.
dependencies { }
