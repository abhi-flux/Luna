plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.abhi.luna"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.abhi.luna"
        minSdk = 26
        targetSdk = 35
        // Goes up by itself with every GitHub build, so Android always sees a newer version.
        versionCode = 100 + (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0)
        versionName = "0.8"

        // Only include phone CPU types (keeps the APK smaller)
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // Every build is signed with the SAME key (the file app/luna-debug.keystore).
    // Android only lets an app update itself when the new version has the same signature.
    // Without this, GitHub makes a new random key each time and updates fail with
    // "app not installed". This is a personal debug key, not a secret.
    signingConfigs {
        getByName("debug") {
            storeFile = file("luna-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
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
    // Vosk: free, offline speech recognition. No account or key needed.
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    implementation("com.alphacephei:vosk-android:0.3.47")
}
