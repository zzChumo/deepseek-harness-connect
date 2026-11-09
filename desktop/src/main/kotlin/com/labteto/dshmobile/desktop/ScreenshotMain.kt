package com.labteto.dshmobile.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.labteto.dshmobile.ui.AppRoot
import java.io.File

/**
 * Headless smoke render for CI/sandbox checks: composes the real ported root offscreen and writes
 * one PNG. This is the only way to see the Windows port's UI from a machine with no display, and it
 * exercises the same code path the window does — resources, fonts, the desktop DI graph, the
 * connect screen's first frame.
 */
fun main(args: Array<String>) {
    System.setProperty("skiko.renderApi", "SOFTWARE")
    val output = File(args.firstOrNull() ?: "/tmp/dsh-desktop-smoke.png")
    // The lifecycle registry insists on being touched from the AWT main thread, exactly like the
    // real window; render inside the event thread so the smoke path matches the app path.
    javax.swing.SwingUtilities.invokeAndWait {
        val drawerProbe = System.getProperty("probe.drawer") == "1"
        val scene = ImageComposeScene(width = 1280, height = 860, density = Density(1f)) {
            DesktopProviders(1280, 860) {
                if (drawerProbe) ProbeDrawerAuto() else AppRoot()
            }
        }
        try {
            // Drive a few seconds of frames: the root's splash/intro animations settle before the
            // routed screen is the thing a user would actually see.
            val frameNanos = 16_000_000L
            var latest: org.jetbrains.skia.Image? = null
            for (frame in 0 until 240) {
                latest = scene.render(frame * frameNanos)
                if (frame % 4 == 0) Thread.sleep(2)
            }
            val data = latest?.encodeToData() ?: error("could not encode the rendered frame")
            output.writeBytes(data.bytes)
            println("rendered ${output.absolutePath} (${data.bytes.size} bytes)")
            // The shared Connect screen probes remembered hosts while it composes; those OkHttp
            // dispatcher threads are not daemons, so without an explicit exit the smoke task would
            // hang after writing the frame.
            kotlin.system.exitProcess(0)
        } finally {
            scene.close()
        }
    }
}
