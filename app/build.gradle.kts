plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.linkshortcut"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.linkshortcut"
        minSdk = 24
        // Deliberately 29: from targetSdk 30 on, resources.arsc must be stored uncompressed and aligned,
        // while the generator repackages the APK with a plain ZipOutputStream.
        targetSdk = 29
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "1.0"
        // Must match the GEN_LABEL constant in ApkGenerator.kt
        manifestPlaceholders["appLabel"] = "Link Generator"
    }
    // Release is signed with the debug key (no own key). Without a signingConfig an unsigned APK would be produced.
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        disable += "ExpiredTargetSdkVersion"
    }

    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.android.tools.build:apksig:8.2.2")
}
