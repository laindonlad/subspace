// The shared mesh: crypto, wire format, mailbox, sync exchange, transport interface.
//
// A plain Kotlin/JVM library on purpose. Nothing in here may import android.* — that is the whole
// reason the Android app and the Windows desktop node can agree byte for byte on
// Wire.canonicalBytes(), which is the one invariant that silently breaks everything if it drifts.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    // 17 to match the Android module. Android Studio's bundled JDK builds both.
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// The number in gradle.properties, where both apps can read it.
val generateVersion by tasks.registering {
    val code = providers.gradleProperty("subspace.version").get()
    val name = providers.gradleProperty("subspace.versionName").get()
    val signer = providers.gradleProperty("subspace.signer").get()
    val folder = layout.buildDirectory.dir("generated/version")
    inputs.property("code", code)
    inputs.property("name", name)
    inputs.property("signer", signer)
    outputs.dir(folder)
    doLast {
        folder.get().file("Version.kt").asFile.writeText(
            "package club.laindon.mesh\n\nobject Version {\n    const val CODE = $code\n" +
                "    const val NAME = \"$name\"\n\n" +
                "    /** SHA-256 of the certificate every version is signed with. */\n" +
                "    const val SIGNER = \"$signer\"\n}\n"
        )
    }
}

kotlin.sourceSets.main {
    kotlin.srcDir(generateVersion)
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")

    // Ed25519 signatures + X25519/ChaCha20-Poly1305 sealed boxes. Pure Java, no JNI, which is
    // what makes one copy of the crypto work on a phone and a PC alike.
    api("org.bouncycastle:bcprov-jdk18on:1.78.1")

    // The hub noticeboard page. Plain JVM, so the desktop node serves the same page the hub
    // phone does, on the same port, from the same code.
    api("org.nanohttpd:nanohttpd:2.3.1")

    // Room annotations only, on the model classes. compileOnly because the annotations are
    // CLASS-retained: the Android app's Room processor reads them off these class files, and the
    // desktop node never needs them at runtime.
    compileOnly("androidx.room:room-common:2.6.1")

    // JSON for the wire format. compileOnly for the same kind of reason: Android ships org.json
    // in the platform, and bundling a second copy into the APK would shadow it confusingly.
    // Each platform supplies the implementation — see the :desktop module.
    compileOnly("org.json:json:20240303")
}
