package dagger.hilt.android

import android.content.Context
import com.labteto.dshmobile.desktop.DesktopGraph

/**
 * The one Hilt entry-point call the app makes from composables. The desktop graph serves the same
 * process-scoped singletons, so the call site needs no desktop-specific branch.
 */
object EntryPointAccessors {
    @JvmStatic
    fun <T : Any> fromApplication(context: Context, entryPoint: Class<T>): T =
        DesktopGraph.entryPoint(entryPoint)
}
