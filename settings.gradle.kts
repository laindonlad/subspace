pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Subspace"

// The mesh itself: shared by the phone and the PC, knows about no platform at all.
include(":core")

// The Android app: Nearby Connections, Compose UI, foreground service.
include(":app")

// The Windows node: Bluetooth RFCOMM over Winsock, SQLite, a console UI.
include(":desktop")

// A simulator of the mesh, to watch on a PC. Never shipped.
include(":sim")
