package android.net

import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** The small slice of Uri the app touches: a file path wrapped for intent/parameter plumbing. */
abstract class Uri {
    abstract override fun toString(): String
    open fun getPath(): String? = null
    open val lastPathSegment: String?
        get() = getPath()?.let { p -> File(p).name.takeIf { it.isNotEmpty() } }

    private class StringUri(private val value: String) : Uri() {
        override fun toString(): String = value

        override fun getPath(): String? = resolveFilePath(value)

        override fun equals(other: Any?): Boolean =
            this === other || (other is StringUri && value == other.value)

        override fun hashCode(): Int = value.hashCode()
    }

    companion object {
        @JvmStatic
        fun parse(uriString: String): Uri = StringUri(uriString)

        @JvmStatic
        fun fromFile(file: File): Uri = StringUri(file.toURI().toString())

        internal fun resolveFilePath(raw: String): String? {
            if (raw.isBlank()) return null
            if (!raw.startsWith("file:", ignoreCase = true)) {
                return runCatching { File(raw).path }.getOrNull()
            }
            // Fast path: standards-compliant RFC 8089 URI (file:///C:/... or file:///home/...)
            runCatching {
                val parsed = URI(raw)
                if (parsed.scheme.equals("file", ignoreCase = true)) {
                    if (parsed.authority.isNullOrEmpty() || parsed.authority.equals("localhost", ignoreCase = true)) {
                        return File(URI("file", null, parsed.path, null)).path
                    }
                }
            }
            // Fallback for legacy / unencoded desktop file:// URIs (including spaces or file://C:\...)
            val stripped = when {
                raw.startsWith("file://localhost/", ignoreCase = true) -> raw.substring("file://localhost".length)
                raw.startsWith("file:///", ignoreCase = true) -> raw.substring("file://".length)
                raw.startsWith("file://", ignoreCase = true) -> raw.substring("file://".length)
                raw.startsWith("file:", ignoreCase = true) -> raw.substring("file:".length)
                else -> raw
            }
            val decoded = runCatching {
                // URLDecoder turns '+' into space; preserve literal '+' in filenames.
                URLDecoder.decode(stripped.replace("+", "%2B"), StandardCharsets.UTF_8)
            }.getOrDefault(stripped)
            // Normalize Windows "/C:/..." form produced by RFC file:///C:/...
            val normalized = if (decoded.length >= 3 && decoded[0] == '/' && decoded[2] == ':' && decoded[1].isLetter()) {
                decoded.substring(1)
            } else {
                decoded
            }
            return runCatching { File(normalized).path }.getOrNull()
        }
    }
}
