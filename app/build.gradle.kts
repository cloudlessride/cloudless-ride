import java.io.File
import java.util.Properties

// AGP 9 compiles Kotlin itself ("built-in Kotlin"), no separate Kotlin plugin needed.
plugins {
    id("com.android.application")
}

// Release signing key: one permanent key, so every release installs over the last one.
// On GitHub Actions it comes from repository secrets (environment variables); on your own
// computer from keystore.properties in the project folder. Neither is ever committed
// (.gitignore). Without a key, release builds fall back to the debug key (fine for testing,
// but such APKs don't install over properly signed ones).
// (Imported above: inside the script "java" means the Gradle java extension, not the package.)
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(env: String, prop: String): String? =
    System.getenv(env)?.takeIf { it.isNotBlank() } ?: keystoreProps.getProperty(prop)?.takeIf { it.isNotBlank() }
val releaseStorePath = signingValue("RELEASE_STORE_FILE", "storeFile")
val releaseStoreFile = releaseStorePath?.let { p -> File(p).let { if (it.isAbsolute) it else rootProject.file(p) } }
val hasReleaseKey = releaseStoreFile?.exists() == true

android {
    namespace = "io.github.cloudlessride"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.cloudlessride"
        minSdk = 34          // Android 14+: Health Connect is part of the system
        targetSdk = 37       // Android 17
        versionCode = 42
        versionName = "0.31"
    }
    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = signingValue("RELEASE_STORE_PASSWORD", "storePassword")
                keyAlias = signingValue("RELEASE_KEY_ALIAS", "keyAlias")
                keyPassword = signingValue("RELEASE_KEY_PASSWORD", "keyPassword")
            }
        }
    }
    buildTypes {
        release {
            // Smallest app: strip unused code and resources.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release")
                            else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Unit tests run on the computer (GitHub), not the phone; Android calls they don't use return defaults.
    testOptions { unitTests.isReturnDefaultValues = true }
}

// No libraries in the app: Bluetooth, GPS, barometer and Health Connect are all used
// directly from Android itself. JUnit is only for the tests on GitHub and never goes into the APK.
dependencies {
    testImplementation("junit:junit:4.13.2")
}
