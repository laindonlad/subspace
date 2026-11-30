// A simulator: people, phones, buildings and radio, to watch how messages spread. Not shipped.
//
// It reuses the real Routes code and the real limits from :core. The forwarding rules themselves are
// modelled in Mesh.kt, because the real mailbox runs on the wall clock and this runs at up to
// thousands of times real speed. ParityTest checks the model against real mailboxes.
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
    implementation(project(":core"))
    testImplementation(project(":desktop"))
    testImplementation("org.json:json:20240303")
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }

application {
    mainClass.set("club.laindon.mesh.sim.MainKt")
    applicationName = "subspace-sim"
    applicationDefaultJvmArgs = listOf("-Xmx4g")
}
