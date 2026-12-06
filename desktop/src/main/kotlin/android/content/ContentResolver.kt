package android.content

import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/**
 * The content-resolver surface the file pickers and the archive export use. Desktop "URIs" are
 * file paths in a thin wrapper, so every method is a file operation.
 */
class ContentResolver {

    fun getType(uri: Uri): String? {
        val path = uri.getPath() ?: return null
        val ext = File(path).extension.lowercase()
        val known = EXTENSION_MIME[ext]
        if (known != null) return known
        return runCatching { java.net.URLConnection.guessContentTypeFromName(path) }.getOrNull()
    }

    companion object {
        private val EXTENSION_MIME = mapOf(
            "webp" to "image/webp",
            "avif" to "image/avif",
            "heic" to "image/heic",
            "heif" to "image/heif",
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "gif" to "image/gif",
            "bmp" to "image/bmp",
            "svg" to "image/svg+xml",
            "ico" to "image/x-icon",
            "pdf" to "application/pdf",
            "md" to "text/markdown",
            "json" to "application/json",
            "yaml" to "application/yaml",
            "yml" to "application/yaml",
            "csv" to "text/csv",
            "txt" to "text/plain",
            "zip" to "application/zip",
        )
    }

    fun openInputStream(uri: Uri): java.io.InputStream? =
        runCatching { uri.getPath()?.let { path -> java.io.FileInputStream(path) } }.getOrNull()

    fun openOutputStream(uri: Uri): java.io.OutputStream? =
        runCatching { uri.getPath()?.let { path -> java.io.FileOutputStream(path) } }.getOrNull()

    fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? {
        val file = uri.getPath()?.let(::File) ?: return null
        if (!file.isFile) return null
        val columns = projection?.toList() ?: listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return FileCursor(file, columns)
    }

    private class FileCursor(private val file: File, private val columns: List<String>) : Cursor {
        private var position = -1
        override fun moveToFirst(): Boolean { position = 0; return true }
        override fun getColumnIndex(columnName: String): Int = columns.indexOf(columnName)
        override fun getString(columnIndex: Int): String? =
            if (columns.getOrNull(columnIndex) == OpenableColumns.DISPLAY_NAME) file.name else null
        override fun getLong(columnIndex: Int): Long =
            if (columns.getOrNull(columnIndex) == OpenableColumns.SIZE) file.length() else -1L
        override fun isNull(columnIndex: Int): Boolean =
            columns.getOrNull(columnIndex) == OpenableColumns.DISPLAY_NAME && file.name.isBlank()
        override fun close() = Unit
    }
}
