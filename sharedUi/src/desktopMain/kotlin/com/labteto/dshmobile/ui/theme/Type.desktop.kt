package com.labteto.dshmobile.ui.theme

import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font

/**
 * Desktop loads the same Geist files the apps get through Compose Resources. The resources API's
 * `Font(...)` factory is @Composable and the shared `create*FontFamily()` expect is not, so the
 * desktop actual reads the TTFs off the classpath instead: `desktopMain.resources` includes
 * `src/commonMain/composeResources`, i.e. the very files the other targets ship.
 */
internal actual fun createUiFontFamily(): FontFamily = FontFamily(
    Font("font/geist_regular.ttf", FontWeight.Normal),
    Font("font/geist_medium.ttf", FontWeight.Medium),
    Font("font/geist_semibold.ttf", FontWeight.SemiBold),
    Font("font/geist_bold.ttf", FontWeight.Bold),
)

internal actual fun createCodeFontFamily(): FontFamily = FontFamily(
    Font("font/geist_mono_regular.ttf", FontWeight.Normal),
    Font("font/geist_mono_medium.ttf", FontWeight.Medium),
    Font("font/geist_mono_semibold.ttf", FontWeight.SemiBold),
)

/** Desktop's line boxes carry no includeFontPadding flag; null is the documented no-op. */
internal actual fun createPlatformTextStyle(): PlatformTextStyle? = null
