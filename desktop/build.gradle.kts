// The PC node: the same mesh as the phone, with Windows Bluetooth under it.
//
// Headless by design. A hub spends its life in a cupboard with the lid shut, so the interface is
// a console REPL plus the noticeboard web page that :core already serves.
plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // Mailbox, sync exchange, wire format, crypto: identical bytes to the phone.
    implementation(project(":core"))

    // :core declares org.json compileOnly because Android ships it in the platform. Off Android,
    // somebody has to supply it, and that somebody is here.
    implementation("org.json:json:20240303")

    // The store. Pure-Java SQLite with the native library bundled per platform, so there is
    // nothing to install on the hub machine.
    implementation("org.xerial:sqlite-jdbc:3.46.1.0")

    // Windows Bluetooth. The JVM has no Bluetooth API at all, so the RFCOMM transport calls
    // Winsock and the Bluetooth device APIs directly through JNA.
    implementation("net.java.dev.jna:jna:5.14.0")
    implementation("net.java.dev.jna:jna-platform:5.14.0")

    // The mailbox code as a QR block in the terminal, so a phone can scan it off the screen.
    implementation("com.google.zxing:core:3.5.3")
}

application {
    mainClass.set("club.laindon.mesh.desktop.MainKt")
    applicationName = "subspace"
}
