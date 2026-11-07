package android.provider

/** The two columns `contentResolver.query` is asked for when describing a picked document. */
object OpenableColumns {
    const val DISPLAY_NAME: String = "_display_name"
    const val SIZE: String = "_size"
}

/** SAF delete is just "delete the file" for the desktop's file-backed URIs. */
object DocumentsContract {
    @JvmStatic
    fun deleteDocument(resolver: android.content.ContentResolver, uri: android.net.Uri): Boolean =
        runCatching { java.io.File(uri.getPath() ?: return false).delete() }.getOrDefault(false)
}
