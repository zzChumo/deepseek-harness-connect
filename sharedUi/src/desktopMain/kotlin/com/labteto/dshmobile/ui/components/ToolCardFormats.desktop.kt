package com.labteto.dshmobile.ui.components

import androidx.compose.runtime.Composable
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

@Composable
internal actual fun shortFileSize(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L)
    if (b < 1024L) return "$b B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = b.toDouble() / 1024.0
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
}

internal actual fun localDateTime(iso: String): String = runCatching {
    val instant = Instant.parse(iso.trim())
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(Locale.getDefault())
        .withZone(ZoneId.systemDefault())
        .format(instant)
}.getOrDefault(iso)

internal actual fun shortWeekdayName(isoDay: Int): String =
    DayOfWeek.of(isoDay).getDisplayName(TextStyle.SHORT, Locale.getDefault())
