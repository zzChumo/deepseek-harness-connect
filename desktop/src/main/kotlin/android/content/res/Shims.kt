package android.content.res

import android.os.LocaleList
import com.labteto.dshmobile.desktop.res.DshRes
import java.util.Locale

/** The app's strings live in the generated desktop resource table, not in an APK resource table. */
class Resources {
    fun getString(id: Int): String = DshRes.string(id, DshRes.activeLocale, emptyArray())
    fun getString(id: Int, vararg formatArgs: Any?): String = DshRes.string(id, DshRes.activeLocale, formatArgs)
    fun getQuantityString(id: Int, quantity: Int, vararg formatArgs: Any?): String =
        DshRes.plural(id, quantity, DshRes.activeLocale, formatArgs)
    fun getText(id: Int): String = getString(id)
    val configuration: Configuration = Configuration()

    companion object {
        private val systemResources = Resources()
        @JvmStatic
        fun getSystem(): Resources = systemResources
    }
}

/** What the app reads from Configuration: the window width and the chosen language. */
class Configuration {
    var screenWidthDp: Int = 1280
    var screenHeightDp: Int = 800
    var densityDpi: Int = 96
    var orientation: Int = ORIENTATION_LANDSCAPE
    var keyboard: Int = 2
    var locales: LocaleList = LocaleList(Locale.getDefault())

    companion object {
        const val ORIENTATION_PORTRAIT: Int = 1
        const val ORIENTATION_LANDSCAPE: Int = 2
        const val KEYBOARD_NOKEYS: Int = 1
    }
}
