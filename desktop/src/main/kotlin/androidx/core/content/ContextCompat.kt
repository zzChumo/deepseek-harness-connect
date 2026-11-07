package androidx.core.content

import android.content.Context
import android.content.Intent

/** Android's foreground-service helper. Windows has no background service: the connection lives in
 *  the process itself, so starting/stopping one is intentionally inert. */
object ContextCompat {
    @JvmStatic
    fun startForegroundService(context: Context, intent: Intent) = Unit

    @JvmStatic
    fun checkSelfPermission(context: Context, permission: String): Int = 0
}
