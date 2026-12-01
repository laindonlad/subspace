// The PC node: the same mesh as the phone, with Windows Bluetooth under it.
//
// A hub in a cupboard runs headless, on a console REPL plus the noticeboard web page that :core
// already serves. With a screen it is a client too: a Swing window with the phone's screens.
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

    // The mesh is tested here rather than in :core because this module has a real store to run it on.
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

application {
    mainClass.set("club.laindon.mesh.desktop.MainKt")
    applicationName = "subspace"
}

// Bluetooth LE on Windows is WinRT, which only .NET reaches without pain. The C# compiler that
// comes with Windows builds the small helper, and the jar carries it: no SDK, nothing to install.
// Anywhere but Windows this is skipped, and the node says BLE is unavailable.
val bleHelperOutput = layout.buildDirectory.dir("ble-helper")
val compileBleHelper by tasks.registering(Exec::class) {
    description = "Compiles the Windows Bluetooth LE helper."
    val windows = System.getenv("SystemRoot") ?: "C:\\Windows"
    val source = layout.projectDirectory.file("src/main/csharp/SubspaceBle.cs").asFile
    val output = bleHelperOutput.get().file("subspace-ble.exe").asFile
    val gac = "$windows\\Microsoft.NET\\assembly\\GAC_MSIL"
    fun facade(name: String) = "/r:$gac\\$name\\v4.0_4.0.0.0__b03f5f7f11d50a3a\\$name.dll"
    fun metadata(name: String) = "/r:$windows\\System32\\WinMetadata\\$name.winmd"

    onlyIf { System.getProperty("os.name").startsWith("Windows") }
    inputs.file(source)
    outputs.dir(bleHelperOutput)
    doFirst { output.parentFile.mkdirs() }
    commandLine(
        "$windows\\Microsoft.NET\\Framework64\\v4.0.30319\\csc.exe",
        "/nologo", "/target:exe", "/platform:x64", "/optimize+", "/out:$output",
        metadata("Windows.Foundation"), metadata("Windows.Devices"), metadata("Windows.Storage"),
        facade("System.Runtime"), facade("System.Threading.Tasks"),
        facade("System.Runtime.InteropServices.WindowsRuntime"),
        source.path,
    )
}

// The Android app, carried inside desktop.jar so that a hub can hand it out over its own Wi-Fi.
// Grid down there is no GitHub to download it from and no app store either, and a PC in a cupboard
// is the one machine in the room that is certainly still switched on.
//
// Inside the jar rather than beside it, for two reasons: the jar is the one file both Windows
// layouts have (the zip's lib/ and the exe's app/), so nothing has to guess at a path the way
// Updater.home() does; and the Update button swaps lib wholesale, so a PC that updates itself is
// handing out the matching app afterwards with nothing further to do.
//
// No dependency on :app, deliberately. :core and :desktop have to keep building with no Android SDK
// in sight - that is the fast way to find out whether a change to the shared mesh compiles.
// mustRunAfter only orders the two when something has asked for both, which updateDownloads does.
// A build with no APK lying about simply carries none, and the node and the web page say so.
val bundleApp by tasks.registering(Copy::class) {
    description = "Carries the Android app, when one has been built, for a hub to hand out."
    from(rootProject.layout.projectDirectory.file("app/build/outputs/apk/debug/app-debug.apk")) {
        // Has to match Updates.APK: that is the name BundledApp looks for and the page serves it as.
        rename { "subspace-android.apk" }
    }
    into(layout.buildDirectory.dir("bundled-app"))
    mustRunAfter(":app:assembleDebug")
}

sourceSets.main {
    resources.srcDir(compileBleHelper)
    resources.srcDir(bundleApp)
}

// A Windows release has to open on a PC with no Java on it: nobody taking a hub home should have to
// install a JDK first. jlink cuts a runtime down to the modules this node really uses and jpackage
// wraps it as an exe. Both ship with the JDK, so making a release needs nothing installed.
//
// Two launchers, because the node is two things (see Main.kt): Subspace.exe opens the window with no
// console sitting behind it, and Subspace-console.exe is the cupboard hub's REPL, and the only one
// that can show --help or --paired.
val nativeModules = listOf(
    // What jdeps finds in the jars.
    "java.base", "java.desktop", "java.instrument", "java.naming", "java.sql", "jdk.unsupported",
    // What it cannot see: the Update button's HTTPS needs the EC cipher suites, a Windows console is
    // rarely UTF-8, and slf4j falls back to java.util.logging.
    "jdk.crypto.ec", "jdk.charsets", "java.logging",
)

// jpackage takes a numeric version only, and versionName carries a -test suffix.
val nativeVersion = providers.gradleProperty("subspace.versionName").get()
    .takeWhile { it.isDigit() || it == '.' }.trim('.').ifEmpty { "1" }

val nativeRuntimeDirectory = layout.buildDirectory.dir("native-runtime")
val nativeImageDirectory = layout.buildDirectory.dir("native")

fun jdkTool(name: String) = File(System.getProperty("java.home"), "bin/$name.exe").path

val nativeRuntime = tasks.register<Exec>("nativeRuntime") {
    description = "Cuts a JDK down to the modules the node uses."
    onlyIf { System.getProperty("os.name").startsWith("Windows") }
    outputs.dir(nativeRuntimeDirectory)
    // jlink will not write into a directory that is already there.
    doFirst { nativeRuntimeDirectory.get().asFile.deleteRecursively() }
    commandLine(
        jdkTool("jlink"),
        "--add-modules", nativeModules.joinToString(","),
        "--strip-debug", "--no-header-files", "--no-man-pages", "--compress", "zip-6",
        "--output", nativeRuntimeDirectory.get().asFile.path,
    )
}

// Without one of its own jpackage gives the exe the Java icon.
val iconFile = layout.buildDirectory.file("icon/subspace.ico")
val nativeIcon = tasks.register<JavaExec>("nativeIcon") {
    description = "Draws the logo as an icon for the exe."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("club.laindon.mesh.desktop.ui.IconFile")
    systemProperty("java.awt.headless", "true")
    outputs.file(iconFile)
    args(iconFile.get().asFile.path)
}

val nativeImage = tasks.register<Exec>("nativeImage") {
    description = "Builds Subspace.exe, with the runtime inside it."
    group = "distribution"
    dependsOn(tasks.named("installDist"), nativeRuntime, nativeIcon)
    onlyIf { System.getProperty("os.name").startsWith("Windows") }
    val lib = layout.buildDirectory.dir("install/${application.applicationName}/lib")
    val consoleLauncher = layout.buildDirectory.file("tmp/subspace-console.properties")
    inputs.dir(lib)
    inputs.dir(nativeRuntimeDirectory)
    inputs.file(iconFile)
    outputs.dir(nativeImageDirectory)
    doFirst {
        // jpackage refuses to write over an app image that is already there. Moved before it is deleted,
        // because Windows refuses to move one that is running, and deleting would take half its files.
        val old = nativeImageDirectory.get().asFile
        val aside = File(old.parentFile, "native.old")
        aside.deleteRecursively()
        if (old.exists() && !old.renameTo(aside)) {
            throw GradleException("Close Subspace first: it is running from $old.")
        }
        aside.deleteRecursively()
        consoleLauncher.get().asFile.apply { parentFile.mkdirs() }.writeText(
            "win-console=true\nicon=" + iconFile.get().asFile.invariantSeparatorsPath + "\n"
        )
    }
    commandLine(
        jdkTool("jpackage"),
        "--type", "app-image",
        "--name", "Subspace",
        "--app-version", nativeVersion,
        "--input", lib.get().asFile.path,
        "--main-jar", "desktop.jar",
        "--main-class", application.mainClass.get(),
        "--runtime-image", nativeRuntimeDirectory.get().asFile.path,
        "--dest", nativeImageDirectory.get().asFile.path,
        "--java-options", "-Xmx256m",
        "--icon", iconFile.get().asFile.path,
        "--add-launcher", "Subspace-console=" + consoleLauncher.get().asFile.path,
    )
}

tasks.register<Zip>("nativeZip") {
    description = "The exe and its runtime, as one download."
    group = "distribution"
    dependsOn(nativeImage)
    from(nativeImageDirectory)
    archiveFileName.set("subspace-windows-native.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
}
