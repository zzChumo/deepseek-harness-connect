package com.labteto.dshmobile.runtime

import com.labteto.dshmobile.ui.screens.connect.BuiltInHarness
import com.labteto.dshmobile.ui.screens.connect.NoBuiltInHarness
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

class BuiltInHarnessHost @Inject constructor() : BuiltInHarness by NoBuiltInHarness {
    val lastDownload: StateFlow<Any?> = MutableStateFlow(null)
    fun refreshRelease() = Unit
    fun isMetered(): Boolean = false
    fun updateApp(onNothingFound: () -> Unit) { onNothingFound() }
    fun setUpBuiltIn() = Unit
    fun uninstall(keepUserData: Boolean) = Unit
}

class RuntimeUpdates @Inject constructor() {
    fun onAppOpen() = Unit
}

fun nextPort(current: Int): Int = if (current >= 65535) 3080 else current + 1
fun termuxSectionStartsOpen(installed: Boolean): Boolean = false

object sandboxNoticeTarget {
    operator fun invoke(onBuiltIn: Boolean, chosen: Any?, selectable: List<String>): String? = null
}
