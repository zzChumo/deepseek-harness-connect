package android.widget

import android.content.Context

/**
 * The platform toast the clipboard fallback uses on phones. Windows has no system toast for
 * arbitrary apps; the app's own in-window toast (DsToastHost) is what the user actually sees, so
 * this is intentionally a no-op instead of a second notification channel.
 */
class Toast private constructor() {
    fun show() = Unit
    fun cancel() = Unit

    companion object {
        const val LENGTH_SHORT: Int = 0
        const val LENGTH_LONG: Int = 1

        @JvmStatic
        fun makeText(context: Context, text: CharSequence, duration: Int): Toast = Toast()
    }
}
