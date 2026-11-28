package android.content

import android.content.res.Resources
import com.labteto.dshmobile.desktop.DesktopRuntime
import java.io.File

/*
 * The Android platform types that the app's non-Android-specific sources touch.
 *
 * The port does not rewrite the app's data layer; it gives the handful of Android types it uses a
 * desktop implementation instead (files under the app's data directory, no-op services, the host
 * browser for ACTION_VIEW links). Everything the app cannot sensibly do on Windows is inert here,
 * and the desktop-only code paths live in desktop/src/main/kotlin/com/labteto/dshmobile/desktop.
 */

open class Context {
    open val applicationContext: Context get() = this
    open val packageName: String get() = "com.labteto.dshmobile"
    open val resources: Resources get() = Resources()
    open val filesDir: File get() = DesktopRuntime.appDataDir
    open val noBackupFilesDir: File get() = filesDir
    open val cacheDir: File get() = DesktopRuntime.cacheDir
    open val contentResolver: ContentResolver get() = DesktopRuntime.contentResolver()

    open fun getSharedPreferences(name: String, mode: Int): SharedPreferences = DesktopRuntime.sharedPreferences(name)
    open fun getString(id: Int): String = resources.getString(id)
    open fun getString(id: Int, vararg formatArgs: Any?): String = resources.getString(id, *formatArgs)
    open fun startActivity(intent: Intent) = DesktopRuntime.openIntent(intent)
    open fun stopService(service: Intent): Boolean = true
    open fun startService(service: Intent): ComponentName? = null
    open fun getSystemService(name: String): Any? = DesktopRuntime.systemService(name)
    open fun <T> getSystemService(serviceClass: Class<T>): T? = DesktopRuntime.systemService(serviceClass.name) as? T

    companion object {
        const val MODE_PRIVATE: Int = 0
        const val NSD_SERVICE: String = "servicediscovery"
        const val CLIPBOARD_SERVICE: String = "clipboard"
        const val VIBRATOR_SERVICE: String = "vibrator"
    }
}

class ComponentName(val packageName: String, val className: String)

/** Only what the app stores: preferences are a small key/value file under the app data directory. */
interface SharedPreferences {
    fun getString(key: String, defValue: String?): String?
    fun getStringSet(key: String, defValues: Set<String>?): Set<String>?
    fun getInt(key: String, defValue: Int): Int
    fun getLong(key: String, defValue: Long): Long
    fun getFloat(key: String, defValue: Float): Float
    fun getBoolean(key: String, defValue: Boolean): Boolean
    fun contains(key: String): Boolean
    val all: Map<String, *>
    fun edit(): Editor

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putStringSet(key: String, values: Set<String>?): Editor
        fun putInt(key: String, value: Int): Editor
        fun putLong(key: String, value: Long): Editor
        fun putFloat(key: String, value: Float): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun commit(): Boolean
        fun apply()
    }
}

/**
 * Intents are only ever built here, never delivered: Windows has no activity stack. `startActivity`
 * opens ACTION_VIEW `http(s):` links in the host browser; everything else is a no-op.
 */
class Intent {
    var action: String? = null
    var data: android.net.Uri? = null
    var packageName: String? = null
    private val extras = HashMap<String, Any?>()

    constructor()
    constructor(action: String) { this.action = action }
    constructor(context: Context, cls: Class<*>) { this.packageName = cls.name }
    constructor(action: String, uri: android.net.Uri) { this.action = action; this.data = uri }

    fun addFlags(flags: Int): Intent = this
    fun putExtra(name: String, value: String?): Intent { extras[name] = value; return this }
    fun putExtra(name: String, value: Boolean): Intent { extras[name] = value; return this }
    fun putExtra(name: String, value: Int): Intent { extras[name] = value; return this }
    fun putExtra(name: String, value: Long): Intent { extras[name] = value; return this }
    fun getStringExtra(name: String): String? = extras[name] as? String
    fun getBooleanExtra(name: String, defaultValue: Boolean): Boolean = extras[name] as? Boolean ?: defaultValue
    fun getIntExtra(name: String, defaultValue: Int): Int = extras[name] as? Int ?: defaultValue
    fun removeExtra(name: String) { extras.remove(name) }
    fun setType(type: String?): Intent = this
    fun setData(data: android.net.Uri): Intent { this.data = data; return this }
    fun setPackage(packageName: String?): Intent { this.packageName = packageName; return this }

    companion object {
        const val ACTION_VIEW: String = "android.intent.action.VIEW"
        const val ACTION_SEND: String = "android.intent.action.SEND"
        const val ACTION_SENDTO: String = "android.intent.action.SENDTO"
        const val ACTION_MAIN: String = "android.intent.action.MAIN"
        const val FLAG_ACTIVITY_SINGLE_TOP: Int = 0x20000000
        const val FLAG_ACTIVITY_NEW_TASK: Int = 0x10000000
        const val FLAG_ACTIVITY_CLEAR_TOP: Int = 0x04000000
    }
}
