package android.net

import java.io.File

/** The small slice of Uri the app touches: a file path wrapped for intent/parameter plumbing. */
class Uri private constructor(private val value: String) {
    override fun toString(): String = value
    fun getPath(): String? = runCatching { File(value.removePrefix("file://")).path }.getOrNull()
    val lastPathSegment: String? get() = getPath()?.substringAfterLast('/')

    companion object {
        @JvmStatic
        fun parse(uriString: String): Uri = Uri(uriString)

        @JvmStatic
        fun fromFile(file: File): Uri = Uri("file://${file.absolutePath}")
    }
}
