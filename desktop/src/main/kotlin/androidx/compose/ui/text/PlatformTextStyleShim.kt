package androidx.compose.ui.text

/**
 * Android's `PlatformTextStyle` takes `includeFontPadding`; the desktop class does not, because
 * the flag is a platform text-layout detail with no desktop meaning. The app's type scale uses it
 * to keep Thai/Devanagari ascenders from clipping on a phone, so the same call is accepted here
 * and simply resolves to the default platform style on Windows.
 */
fun PlatformTextStyle(includeFontPadding: Boolean = true): PlatformTextStyle =
    PlatformTextStyle(spanStyle = null, paragraphStyle = null)
