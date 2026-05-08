plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "com.example.repro"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.repro"
        minSdk = 23
        targetSdk = 34
        versionCode = 2
        versionName = "1.1"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            // Use debug signing so we can install without a real keystore.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Pin to the customer's exact SDK version (see issue #3413).
    implementation("com.datadoghq:dd-sdk-android-core:3.9.1")
    implementation("com.datadoghq:dd-sdk-android-trace:3.9.1")

    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
}
