package android.text.format

object Formatter {
    fun formatShortFileSize(context: android.content.Context?, sizeBytes: Long): String {
        if (sizeBytes < 1024) return "$sizeBytes B"
        val kb = sizeBytes / 1024.0
        if (kb < 1024) return String.format(java.util.Locale.ROOT, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(java.util.Locale.ROOT, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(java.util.Locale.ROOT, "%.1f GB", gb)
    }
}
