package androidx.compose.ui.text.font

import com.labteto.dshmobile.desktop.res.DshRes

/*
 * The Android `Font(resId, weight, style)` factory resolves a font resource lazily at layout time.
 * The desktop port has no resource table, so this overload resolves the id against the fonts the
 * generator copied out of `app/src/main/res/font`, and hands back the Compose Desktop font object —
 * the app's own `FontFamily(Font(R.font.geist_*, ...))` declarations compile unchanged.
 */
fun Font(
    resId: Int,
    weight: FontWeight = FontWeight.Normal,
    style: FontStyle = FontStyle.Normal,
): Font {
    val path = DshRes.fontFile(resId) ?: error("no desktop font for R.font id $resId")
    return androidx.compose.ui.text.platform.Font("dsh-res/$path", weight, style)
}
