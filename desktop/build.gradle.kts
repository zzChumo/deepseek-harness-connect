// Windows & Linux x86_64 desktop port of DSH Mobile (DSH Connect).
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
//
// This module is the Compose Multiplatform desktop target. It reuses:
//   * `:core` and `:sharedUi` directly from upstream;
//   * the Android app's pure-Compose UI/data sources (app/src/main/java) by staging a filtered copy
//     that excludes Android-platform files (services, notifications, DataStore wiring, camera QR,
//     Termux bridge, Android graphics previews). Each excluded file has a desktop counterpart under
//     desktop/src/main/kotlin.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    // Versions come from gradle/libs.versions.toml (composeMultiplatform = 1.7.1) so the root
    // build's `apply false` aliases and this module agree on a single Compose version, which also
    // matches the :sharedUi module the port now has to consume.
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":sharedUi"))
    implementation(libs.androidx.window.core)

    implementation(compose.desktop.currentOs)
    implementation(compose.animation)
    implementation(compose.foundation)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)

    implementation(libs.kotlinx.coroutines.core)
    // Dispatchers.Main on the desktop is AWT/Swing's event thread; viewModelScope needs it.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)

    // Approved Windows replacements: mDNS discovery (JmDNS), Windows DPAPI (JNA), PDF preview (PDFBox).
    implementation("org.jmdns:jmdns:3.6.2")
    implementation("net.java.dev.jna:jna:5.14.0")
    implementation("net.java.dev.jna:jna-platform:5.14.0")
    implementation("org.apache.pdfbox:pdfbox:2.0.31")
    // An original app dependency: document front-matter parsing on the details screen.
    implementation("org.yaml:snakeyaml:2.5")

    // AndroidX Lifecycle's Compose Multiplatform port provides the same androidx.lifecycle.compose
    // package names the app already imports (collectAsStateWithLifecycle, viewModel, ...).
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")

    // AndroidX DataStore's preferences core is KMP; the desktop module supplies the file-backed
    // DataStore itself, so the app's HostsStore/SessionStore data classes compile unchanged.
    implementation("androidx.datastore:datastore-preferences-core:1.1.1")

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

/**
 * Reuse the Android app's UI/data sources rather than re-typing them. Only Android-platform files
 * are excluded; each one has a desktop counterpart under desktop/src/main/kotlin.
 */
// Only Android-platform files are excluded; each one has a desktop counterpart under
// desktop/src/main/kotlin. The filtered copy is staged into the build directory first: a source
// set assembled from a directory outside the module has to see real files, not a filtered tree.
val reusedAppSources = layout.buildDirectory.dir("reused-app-sources")
val syncReusedAppSources = tasks.register<Sync>("syncReusedAppSources") {
    from(rootProject.file("app/src/main/java")) {
        include("**/*.kt")
        exclude(
            "com/labteto/dshmobile/MainActivity.kt",
            "com/labteto/dshmobile/DshApplication.kt",
            "com/labteto/dshmobile/di/AppModule.kt",
            "com/labteto/dshmobile/connection/ConnectionManager.kt",
            "com/labteto/dshmobile/connection/ConnectionService.kt",
            "com/labteto/dshmobile/connection/MdnsDiscovery.kt",
            "com/labteto/dshmobile/connection/RelayCredentialStore.kt",
            "com/labteto/dshmobile/connection/KeepAliveWorker.kt",
            "com/labteto/dshmobile/connection/StartedActivities.kt",
            "com/labteto/dshmobile/notify/**",
            "com/labteto/dshmobile/runtime/**",
            "com/labteto/dshmobile/termux/TermuxBridge.kt",
            "com/labteto/dshmobile/termux/TermuxHarnessController.kt",
            "com/labteto/dshmobile/termux/TermuxResultReceiver.kt",
            "com/labteto/dshmobile/update/**",
            "com/labteto/dshmobile/ui/adaptive/CaptionBar.kt",
            "com/labteto/dshmobile/ui/adaptive/WindowFold.kt",
            "com/labteto/dshmobile/ui/components/DsFullScreen.kt",
            "com/labteto/dshmobile/ui/components/AndroidHaptics.kt",
            "com/labteto/dshmobile/ui/components/HapticEngine.kt",
            "com/labteto/dshmobile/ui/components/HapticPlanner.kt",
            "com/labteto/dshmobile/ui/components/HapticTicker.kt",
            "com/labteto/dshmobile/ui/components/Haptics.kt",
            "com/labteto/dshmobile/ui/components/SecureContent.kt",
            "com/labteto/dshmobile/ui/input/ClipContent.kt",
            "com/labteto/dshmobile/ui/input/DropTarget.kt",
            "com/labteto/dshmobile/ui/input/KeyEvents.kt",
            "com/labteto/dshmobile/ui/media/AttachmentImages.kt",
            "com/labteto/dshmobile/ui/screens/harnesssettings/AccountText.kt",
            "com/labteto/dshmobile/ui/screens/pair/QrPhotoDecoder.kt",
            "com/labteto/dshmobile/ui/screens/pair/QrScanSheet.kt",
            "com/labteto/dshmobile/ui/screens/pair/QrImageDecoder.kt",
            // Only the Android-DocumentsContract / Android-Settings parts of ui/screens/runtime are
            // excluded; the cards, settings entry, setup page, control page, overlay, widgets,
            // command choice, and sandbox notice are pure Compose and reused directly from :app.
            "com/labteto/dshmobile/ui/screens/runtime/ProjectDialogs.kt",
            "com/labteto/dshmobile/ui/screens/runtime/ProjectsPage.kt",
            "com/labteto/dshmobile/ui/screens/runtime/RuntimeSystem.kt",
            "com/labteto/dshmobile/ui/update/**",
            // Android-graphics-only parts of the workspace screen; each has a desktop replacement
            // (PDF via PDFBox, images via Skia, etc.) under desktop/src/main/kotlin.
            "com/labteto/dshmobile/ui/screens/main/TerminalPanel.kt",
            "com/labteto/dshmobile/ui/screens/main/preview/BinaryViews.kt",
            "com/labteto/dshmobile/ui/screens/main/preview/DocumentPreview.kt",
            "com/labteto/dshmobile/ui/screens/main/preview/ImageViews.kt",
            "com/labteto/dshmobile/ui/screens/main/preview/MarkdownPageView.kt",
            "com/labteto/dshmobile/ui/screens/main/preview/MediaViews.kt",
            "com/labteto/dshmobile/ui/screens/main/preview/PdfViews.kt",
            "com/labteto/dshmobile/ui/screens/main/preview/PreviewLoader.kt",
            "com/labteto/dshmobile/ui/screens/main/preview/WebViews.kt",
            "com/labteto/dshmobile/ui/screens/settings/HapticsPanel.kt",
            // Android-specific WebView UI addons, in-app browser and speech recognition
            "com/labteto/dshmobile/ui/addons/UiAddonsHost.kt",
            "com/labteto/dshmobile/ui/addons/UiAddonsWebView.kt",
            "com/labteto/dshmobile/ui/addons/UiAddonsInput.kt",
            "com/labteto/dshmobile/ui/addons/UiAddonsPolicy.kt",
            "com/labteto/dshmobile/ui/addons/UiAddonsRecovery.kt",
            "com/labteto/dshmobile/ui/addons/UiAddonsLayer.kt",
            "com/labteto/dshmobile/ui/screens/main/browser/**",
            "com/labteto/dshmobile/ui/voice/AndroidSpeechEngine.kt",
            "com/labteto/dshmobile/ui/screens/main/ComposerDictation.kt",
        )
    }
    into(reusedAppSources)
}
kotlin.sourceSets["main"].kotlin.srcDir(reusedAppSources)
tasks.named("compileKotlin") { dependsOn(syncReusedAppSources) }

tasks.test {
    systemProperty("java.awt.headless", "true")
    testLogging {
        events("passed", "skipped", "failed")
    }
}

/** Renders the ported root offscreen to a PNG — the headless way to verify the desktop UI. */
tasks.register<JavaExec>("renderSmoke") {
    group = "verification"
    description = "Renders the desktop UI offscreen to /tmp/dsh-desktop-smoke.png"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.labteto.dshmobile.desktop.ScreenshotMainKt")
    jvmArgs("-Dskiko.renderApi=SOFTWARE", "-Djava.awt.headless=true", "-Xmx2g")
}


// --------------------------------------------------------------------------------------------
// Windows app image: what the NSIS installer stages under %PROGRAMFILES64%\DSH Connect.
// The runtime classpath used for local Linux runs carries Linux Skiko natives, so a second
// configuration adds the Windows x64 ones and the staging task keeps only those. The bundled JRE
// is the same Temurin build the packaging pipeline verified.
// --------------------------------------------------------------------------------------------
fun org.gradle.api.attributes.AttributeContainer.copyAttributesFrom(other: org.gradle.api.attributes.AttributeContainer) {
    other.keySet().forEach { key ->
        @Suppress("UNCHECKED_CAST")
        val typed = key as org.gradle.api.attributes.Attribute<Any?>
        attribute(typed, other.getAttribute(key))
    }
}

val linuxRuntime by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    extendsFrom(configurations["runtimeClasspath"])
    attributes { copyAttributesFrom(configurations["runtimeClasspath"].attributes) }
}

val windowsRuntime by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    extendsFrom(configurations["runtimeClasspath"])
    // Same variant attributes as the runtime classpath, or the compose.desktop dependency below
    // would be resolved against nothing and Gradle would call every variant ambiguous.
    attributes { copyAttributesFrom(configurations["runtimeClasspath"].attributes) }
}
dependencies {
    add("windowsRuntime", compose.desktop.windows_x64)
    add("linuxRuntime", compose.desktop.linux_x64)
}

val stageLinuxApp = tasks.register<Sync>("stageLinuxApp") {
    // The 0.20.0 graph resolves a jar both through the module runtime and through the platform
    // variant; the staged image only needs one copy.
    duplicatesStrategy = org.gradle.api.file.DuplicatesStrategy.EXCLUDE
    group = "distribution"
    description = "Assembles the Linux x86_64 app image (jars only; the deb depends on the system JRE)."
    dependsOn(tasks.named("jar"))
    into(layout.buildDirectory.dir("linux/app"))
    from(configurations["linuxRuntime"].filter {
        !it.name.contains("windows") && !it.name.contains("macos") && !it.name.contains("linux-arm64")
    }) { into("lib") }
    from(tasks.named("jar")) { into("lib") }
}

val stageWindowsApp = tasks.register<Sync>("stageWindowsApp") {
    // The 0.20.0 graph resolves a jar both through the module runtime and through the platform
    // variant; the staged image only needs one copy.
    duplicatesStrategy = org.gradle.api.file.DuplicatesStrategy.EXCLUDE
    group = "distribution"
    description = "Assembles the Windows x64 app image (jars + bundled JRE + installer icon)."
    dependsOn(tasks.named("jar"))
    into(layout.buildDirectory.dir("windows/app"))
    from(configurations["windowsRuntime"].filter { !it.name.contains("linux") && !it.name.contains("macos") }) {
        into("lib")
    }
    from(tasks.named("jar")) { into("lib") }
    from(layout.buildDirectory.dir("windows/jre")) { into("runtime") }
    from(rootProject.file("packaging/icon/DSH-Connect.ico"))
    from(rootProject.file("packaging/cache/sherpa-onnx/win-x64")) {
        into("runtime/sherpa-onnx")
        include("sherpa-onnx-offline.exe", "*.dll")
    }
    from(layout.buildDirectory.dir("windows/jre/bin")) {
        into("runtime/sherpa-onnx")
        include("msvcp140.dll", "vcruntime140.dll", "vcruntime140_1.dll")
    }
    from(rootProject.file("packaging/cache/sherpa-onnx")) {
        into("runtime/sherpa-onnx/models")
        include("model.int8.onnx", "tokens.txt")
    }
    doLast {
        // Generate app.jar with Class-Path pointing to all jars in lib/
        val appDir = destinationDir
        val libDir = File(appDir, "lib")
        val jars = libDir.listFiles { _, name -> name.endsWith(".jar") }?.map { "lib/${it.name}" }?.sorted() ?: emptyList()
        val manifest = Manifest()
        val attrs = manifest.mainAttributes
        attrs[Attributes.Name.MANIFEST_VERSION] = "1.0"
        attrs[Attributes.Name.MAIN_CLASS] = "com.labteto.dshmobile.desktop.MainKt"
        attrs[Attributes.Name.CLASS_PATH] = jars.joinToString(" ")
        val targetJar = File(appDir, "app.jar")
        JarOutputStream(targetJar.outputStream(), manifest).use { }
    }
}

/** Unpacks the cached Temurin JRE and strips its versioned top directory. */
val extractWindowsJre = tasks.register<Copy>("extractWindowsJre") {
    group = "distribution"
    from(zipTree(rootProject.file("packaging/cache/temurin17-jre-win-x64.zip"))) {
        eachFile { relativePath = RelativePath(true, *relativePath.segments.drop(1).toTypedArray()) }
        includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("windows/jre"))
}
tasks.named("stageWindowsApp") { dependsOn(extractWindowsJre) }

compose.desktop {
    application {
        mainClass = "com.labteto.dshmobile.desktop.MainKt"
        jvmArgs(
            "-Xms64m",
            "-Xmx768m",
            "-XX:+UseG1GC",
            "-XX:+UseStringDeduplication",
            "-XX:MinHeapFreeRatio=10",
            "-XX:MaxHeapFreeRatio=30",
            "-XX:G1PeriodicGCInterval=60000",
            "-XX:+G1PeriodicGCInvokesConcurrent",
        )
    }
}
