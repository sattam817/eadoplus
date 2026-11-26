plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.custom.eado.cockpit"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.custom.eado.cockpit"
        minSdk = 33
        targetSdk = 35
        versionCode = 2
        versionName = "1.1.0-EadoPlus"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
    }

    lint {
        // The launcher needs to list every installed app (it is the Home screen).
        disable += "QueryAllPackagesPermission"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")

    // MapLibre Native Android SDK (100% Offline, No API Key Required)
    implementation("org.maplibre.gl:android-sdk:11.5.1")
}
