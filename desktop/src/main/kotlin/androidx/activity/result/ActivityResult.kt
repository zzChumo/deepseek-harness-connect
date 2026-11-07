package androidx.activity.result

/** Marker type for a declarative activity-result contract (desktop replacements live alongside). */
abstract class ActivityResultContract<I, O>

/** A launcher handed to a click handler; calling it runs the desktop picker synchronously. */
class ActivityResultLauncher<I>(private val block: (I) -> Unit) {
    fun launch(input: I) = block(input)
}
