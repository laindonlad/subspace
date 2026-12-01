// Root build file. Plugin versions are declared here and applied in the modules.
plugins {
    id("com.android.application") version "8.6.1" apply false
    id("org.jetbrains.kotlin.android") version "2.0.20" apply false
    id("org.jetbrains.kotlin.jvm") version "2.0.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.20" apply false
    id("com.google.devtools.ksp") version "2.0.20-1.0.25" apply false
}

// Builds both apps into the clone of the public subspace-downloads repository beside this one, with the
// version.json that the Update button reads. Only built files go there: this source is private.
tasks.register("updateDownloads") {
    // The tests because IdentityTest is what stops a release that would give everyone a new address.
    dependsOn(":app:assembleRelease", ":desktop:distZip", ":desktop:nativeZip", ":desktop:test")
    // The exe download goes beside the zip, not in place of it. `Updates.ZIP` is what the PC's
    // Update button fetches, and only the zip layout can replace itself: an app image has `app/`
    // and `runtime/` instead of the `desktop.jar` beside `bin/subspace.bat` that `Updater.home`
    // looks for, so the exe says so and asks to be downloaded again by hand.
    val built = mapOf(
        "subspace-android.apk" to file("app/build/outputs/apk/release/app-release.apk"),
        "subspace-windows.zip" to file("desktop/build/distributions/subspace.zip"),
        "subspace-windows-exe.zip" to file("desktop/build/distributions/subspace-windows-native.zip"),
    )
    val downloads = file("../subspace-downloads")
    val code = providers.gradleProperty("subspace.version").get()
    val name = providers.gradleProperty("subspace.versionName").get()
    val signer = providers.gradleProperty("subspace.signer").get()
    // The same key the APK is signed with: see app/build.gradle.kts.
    val ownKeystore = providers.gradleProperty("subspace.keystore").orNull
    val keystore = file(ownKeystore ?: (System.getProperty("user.home") + "/.android/debug.keystore"))
    val keyPassword = if (ownKeystore == null) "android" else providers.gradleProperty("subspace.keystore.password").get()
    val keyAlias = providers.gradleProperty("subspace.keystore.alias").getOrElse("androiddebugkey")
    doLast {
        if (!File(downloads, ".git").exists()) {
            throw GradleException("Clone the subspace-downloads repository to $downloads first.")
        }
        // Before anything is copied. Android will not install an APK over one signed with another key,
        // and the only way past that is uninstalling, which deletes the person's identity and messages.
        val apk = built.getValue("subspace-android.apk")
        val signers = com.android.apksig.ApkVerifier.Builder(apk).build().verify().signerCertificates.map {
            java.security.MessageDigest.getInstance("SHA-256").digest(it.encoded)
                .joinToString("") { b -> "%02x".format(b) }
        }
        if (signers != listOf(signer)) {
            throw GradleException(
                "Not published. The APK is signed with $signers, but people have $signer, so nobody could " +
                    "update without uninstalling, which deletes their identity and messages. Copy " +
                    ".android/debug.keystore from the PC that has that key into this user's .android folder."
            )
        }
        // A debug build hands its keys to anybody with the unlocked phone and a cable.
        val manifest = com.android.apksig.apk.ApkUtils.getAndroidManifest(
            com.android.apksig.util.DataSources.asDataSource(java.nio.ByteBuffer.wrap(apk.readBytes()))
        )
        if (com.android.apksig.apk.ApkUtils.getDebuggableFromBinaryAndroidManifest(manifest)) {
            throw GradleException("Not published. The APK is a debug build.")
        }
        // Under any other id it would install beside the old app, as somebody new.
        if ("\"applicationId\": \"club.laindon.mesh\"" !in File(apk.parentFile, "output-metadata.json").readText()) {
            throw GradleException("Not published. The Android applicationId is no longer club.laindon.mesh.")
        }
        val keys = java.security.KeyStore.getInstance(keystore, keyPassword.toCharArray())
        val certificate = keys.getCertificate(keyAlias).encoded
        val certificateHash = java.security.MessageDigest.getInstance("SHA-256").digest(certificate)
            .joinToString("") { b -> "%02x".format(b) }
        if (certificateHash != signer) {
            throw GradleException("Not published. The key in $keystore is not the one updates have to be signed with.")
        }
        val files = built.map { (to, from) ->
            from.copyTo(File(downloads, to), overwrite = true)
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(from.readBytes())
                .joinToString("") { "%02x".format(it) }
            "    \"$to\": { \"sha256\": \"$hash\", \"size\": ${from.length()} }"
        }
        // Once in the open for versions up to 0.11, which read only that, and once signed, for the rest.
        // In the one file, so that GitHub's cache cannot serve one half with another version's other half.
        val body = "  \"version\": $code,\n  \"name\": \"$name\",\n  \"files\": {\n" +
            files.joinToString(",\n") + "\n  }"
        val signed = "{\n$body\n}\n".toByteArray()
        val signature = java.security.Signature.getInstance("SHA256withRSA").run {
            initSign(keys.getKey(keyAlias, keyPassword.toCharArray()) as java.security.PrivateKey)
            update("subspace-update/1\n".toByteArray()) // Updates.SIGNED_AS
            update(signed)
            sign()
        }
        val b64 = java.util.Base64.getUrlEncoder().withoutPadding()
        File(downloads, "version.json").writeText(
            "{\n$body,\n" + listOf("signed" to signed, "certificate" to certificate, "signature" to signature)
                .joinToString(",\n") { (k, v) -> "  \"$k\": \"" + b64.encodeToString(v) + "\"" } + "\n}\n"
        )
    }
}
