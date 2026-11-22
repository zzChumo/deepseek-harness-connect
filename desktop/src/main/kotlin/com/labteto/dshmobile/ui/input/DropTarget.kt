package com.labteto.dshmobile.ui.input

import android.net.Uri
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipboardManager
import com.labteto.dshmobile.desktop.DesktopRuntime
import java.awt.Image
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.image.BufferedImage
import java.io.File
import java.net.URI
import javax.imageio.ImageIO

fun Modifier.attachmentDropTarget(
    enabled: Boolean,
    onActiveChange: (Boolean) -> Unit,
    onDrop: (files: List<Uri>, text: String) -> Boolean,
): Modifier = this

private val URI_LIST_FLAVOR = runCatching {
    DataFlavor("text/uri-list;class=java.lang.String")
}.getOrNull()

/**
 * Desktop clipboard paste for files and images (Ctrl+V / Shift+Insert in the composer).
 *
 * - Files copied in Windows Explorer / macOS Finder arrive via [DataFlavor.javaFileListFlavor].
 * - Files copied in Linux file managers (GNOME Files / Dolphin) often arrive as `text/uri-list`.
 * - Screenshots and copied images arrive via [DataFlavor.imageFlavor]; we encode them to a
 *   temporary PNG under [DesktopRuntime.cacheDir] so the standard attachment uploader can stream
 *   them to the harness.
 * - Plain text returns an empty list so the composer leaves it to normal text paste.
 */
fun clipboardFiles(clipboard: ClipboardManager, context: android.content.Context): List<Uri> {
    val transferable = runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.getContents(null)
    }.getOrNull() ?: return emptyList()

    // 1. Standard file list (Windows Explorer, macOS Finder, some Linux apps).
    if (transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
        val files = runCatching {
            @Suppress("UNCHECKED_CAST")
            (transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>)
                ?.filterIsInstance<File>()
                ?.filter { it.isFile }
                .orEmpty()
        }.getOrDefault(emptyList())
        if (files.isNotEmpty()) return files.map(Uri::fromFile)
    }

    // 2. Linux `text/uri-list` (GNOME Files / Nautilus, Dolphin, Thunar).
    if (URI_LIST_FLAVOR != null && transferable.isDataFlavorSupported(URI_LIST_FLAVOR)) {
        val uris = runCatching {
            val raw = transferable.getTransferData(URI_LIST_FLAVOR) as? String ?: return@runCatching emptyList()
            raw.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && it.startsWith("file:", ignoreCase = true) }
                .mapNotNull { line -> runCatching { File(URI(line)) }.getOrNull() }
                .filter { it.isFile }
                .map(Uri::fromFile)
                .toList()
        }.getOrDefault(emptyList())
        if (uris.isNotEmpty()) return uris
    }

    // 3. Bitmap image (Win+Shift+S, Snipping Tool, browser/chat "Copy Image", Linux screenshots).
    if (transferable.isDataFlavorSupported(DataFlavor.imageFlavor)) {
        val saved = runCatching {
            val img = transferable.getTransferData(DataFlavor.imageFlavor) as? Image ?: return@runCatching null
            val buffered = toBufferedImage(img) ?: return@runCatching null
            val dir = File(DesktopRuntime.cacheDir, "clipboard").apply { mkdirs() }
            val outFile = File(dir, "clipboard-${System.currentTimeMillis()}.png")
            ImageIO.write(buffered, "png", outFile)
            Uri.fromFile(outFile)
        }.getOrNull()
        if (saved != null) return listOf(saved)
    }

    return emptyList()
}

private fun toBufferedImage(image: Image): BufferedImage? {
    if (image is BufferedImage) return image
    val width = image.getWidth(null)
    val height = image.getHeight(null)
    if (width <= 0 || height <= 0) return null
    val buffered = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val g = buffered.createGraphics()
    try {
        g.drawImage(image, 0, 0, null)
    } finally {
        g.dispose()
    }
    return buffered
}
