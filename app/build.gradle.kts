plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "club.laindon.mesh"
    compileSdk = 35

    defaultConfig {
        applicationId = "club.laindon.mesh"
        minSdk = 24          // Android 7.0 — covers the old phones likely to become hubs
        targetSdk = 35
        versionCode = 1
        versionName = "0.1-test"
    }

    buildTypes {
        debug {
            // Sideloaded test builds: keep everything readable, no shrinking.
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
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
    buildFeatures {
        compose = true
    }
    packaging {
        resources.excludes += setOf(
            "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            "META-INF/DEPENDENCIES",
            "META-INF/LICENSE*",
            "META-INF/NOTICE*",
        )
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-service:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // Offline transport: Bluetooth / BLE / Wi-Fi, no internet needed.
    implementation("com.google.android.gms:play-services-nearby:19.3.0")

    // Ed25519 signatures + X25519/ChaCha20-Poly1305 sealed boxes (pure Java, no JNI).
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")

    // Hub mode: tiny HTTP server for the Wi-Fi noticeboard page.
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    // Mailbox code as a QR image.
    implementation("com.google.zxing:core:3.5.3")
}
