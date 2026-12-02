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
        versionCode = providers.gradleProperty("subspace.version").get().toInt()
        versionName = providers.gradleProperty("subspace.versionName").get()
    }

    // The key people's installs are signed with. It began as this PC's debug key, and has to stay the
    // same key for ever (see subspace.signer). It need not stay under the debug password, which everybody
    // knows: put a copy in a keystore with its own, and name it in the gradle.properties in the user's
    // .gradle folder, never in this one.
    val keystore = providers.gradleProperty("subspace.keystore").orNull
    if (keystore != null) {
        signingConfigs.create("publish") {
            storeFile = file(keystore)
            storePassword = providers.gradleProperty("subspace.keystore.password").get()
            keyAlias = providers.gradleProperty("subspace.keystore.alias").getOrElse("androiddebugkey")
            keyPassword = storePassword
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        // What is published. Not shrunk, so that a field test's stack traces can be read, and not
        // debuggable: a debug build lets anybody with the unlocked phone and a cable copy its keys out.
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (keystore != null) "publish" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // :core uses java.util.Base64, which Android only has from API 26. minSdk is 24.
        isCoreLibraryDesugaringEnabled = true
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
    // The mesh itself. Everything in here is the Android shell around it.
    implementation(project(":core"))
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.2")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-service:2.8.6")
    // Whether any of the app is on screen, so that an update does not restart it under somebody's thumb.
    implementation("androidx.lifecycle:lifecycle-process:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Room. The entities themselves live in :core, annotated there; the processor reads them
    // off that module's class files.
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // Phone-to-phone transport: Bluetooth / BLE / Wi-Fi, no internet needed. Android only, which
    // is why :core also has an RFCOMM transport for reaching a PC hub.
    implementation("com.google.android.gms:play-services-nearby:19.3.0")

    // Mailbox code as a QR image, and the camera that reads somebody else's. Both work offline.
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    // BouncyCastle (crypto) and NanoHTTPD (the noticeboard page) arrive through :core, which
    // exposes them as `api` because both platforms need the same ones.
}
