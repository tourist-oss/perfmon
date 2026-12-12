plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "com.perfmon"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.perfmon"
        minSdk = 26
        targetSdk = 35
        versionCode = 16
        versionName = "0.16"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        aidl = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
