package android.net

import java.io.File

/** The small slice of Uri the app touches: a file path wrapped for intent/parameter plumbing. */
abstract class Uri {
    abstract override fun toString(): String
    open fun getPath(): String? = null
    open val lastPathSegment: String? get() = getPath()?.substringAfterLast('/')

    private class StringUri(private val value: String) : Uri() {
        override fun toString(): String = value
        override fun getPath(): String? = runCatching { File(value.removePrefix("file://")).path }.getOrNull()
    }

    companion object {
        @JvmStatic
        fun parse(uriString: String): Uri = StringUri(uriString)

        @JvmStatic
        fun fromFile(file: File): Uri = StringUri("file://${file.absolutePath}")
    }
}
