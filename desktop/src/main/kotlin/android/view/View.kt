package android.view

/** The one View method the app calls off the Android view tree. */
class View {
    fun announceForAccessibility(text: CharSequence?) = Unit
}

/** Key constants used by `ShortcutCatalog.kt`. */
object KeyEvent {
    const val META_CTRL_ON: Int = 0x1000
    const val META_SHIFT_ON: Int = 0x0001
    const val KEYCODE_ENTER: Int = 66
    const val KEYCODE_K: Int = 39
    const val KEYCODE_SLASH: Int = 76
    const val KEYCODE_N: Int = 42
    const val KEYCODE_F: Int = 34
    const val KEYCODE_B: Int = 30
    const val KEYCODE_M: Int = 41
    const val KEYCODE_COMMA: Int = 55
    const val KEYCODE_ESCAPE: Int = 111
}
