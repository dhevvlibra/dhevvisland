plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Nomor build dari GitHub Actions, supaya tiap APK baru bisa di-install menimpa versi lama.
val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.dhevv.island"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dhevv.island"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    // Kunci tanda tangan tetap (disimpan di repo). Tanpa ini, tiap build di GitHub pakai kunci acak
    // dan update tidak bisa di-install di atas versi lama ("paket bentrok").
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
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
}

// Sengaja tanpa dependency tambahan: semua pakai framework Android supaya build ringan & minim error.
