package android.os

import java.util.Locale

object Build {
    object VERSION {
        /** Windows 11 era; the app's API-gated branches all take the modern path. */
        const val SDK_INT: Int = 35
        const val CODENAME: String = "REL"
        const val RELEASE: String = "15"
    }

    /** Null on the desktop: the app only uses these to label the device that holds a pairing. */
    val MANUFACTURER: String? = null
    val MODEL: String? = System.getProperty("os.name") ?: "Windows"
    val DEVICE: String? = MODEL
}

object SystemClock {
    fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000
    fun uptimeMillis(): Long = System.nanoTime() / 1_000_000
    fun currentThreadTimeMillis(): Long = System.nanoTime() / 1_000_000
}

class LocaleList(vararg locales: Locale) {
    private val items: List<Locale> = locales.toList().ifEmpty { listOf(Locale.getDefault()) }
    val size: Int get() = items.size
    operator fun get(index: Int): Locale = items[index]
    fun isEmpty(): Boolean = items.isEmpty()
    fun toLanguageTags(): String = items.joinToString(",") { it.toLanguageTag() }
}
