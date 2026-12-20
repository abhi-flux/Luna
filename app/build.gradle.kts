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
        versionCode = 3
        versionName = "0.3"

        // Only include phone CPU types (keeps the APK smaller)
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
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
