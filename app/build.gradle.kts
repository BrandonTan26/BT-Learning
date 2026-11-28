plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.personal.btlearning"
    compileSdk = 34

    val buildNum = (project.findProperty("appBuildNum") as String?)?.toIntOrNull() ?: 1
    val geminiKey = (project.findProperty("geminiApiKey") as String?)?.trim()?.replace("\"", "") ?: ""

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.personal.btlearning"
        minSdk = 24
        targetSdk = 34
        versionCode = buildNum.coerceAtLeast(1)
        versionName = "BT-V.2.${buildNum} ULTIMATE"
        buildConfigField("String", "DEFAULT_GEMINI_KEY", "\"$geminiKey\"")
    }

    signingConfigs {
        getByName("debug") {
            val ks = rootProject.file("bt-permanent.keystore")
            if (ks.exists()) {
                storeFile = ks
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
}
