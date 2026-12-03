package com.labteto.dshmobile.ui.screens.main

import androidx.compose.runtime.Composable
import com.labteto.dshmobile.core.usage.UsageLabels
import com.labteto.dshmobile.shared.resources.Res
import com.labteto.dshmobile.shared.resources.quota_compact_day
import com.labteto.dshmobile.shared.resources.quota_compact_hour
import com.labteto.dshmobile.shared.resources.quota_compact_minute
import com.labteto.dshmobile.shared.resources.quota_compact_session
import com.labteto.dshmobile.shared.resources.quota_compact_week
import java.text.DecimalFormatSymbols
import java.util.Locale
import org.jetbrains.compose.resources.stringResource

@Composable
actual fun quotaLabels(): UsageLabels {
    val symbols = DecimalFormatSymbols.getInstance(Locale.getDefault())
    val zero = symbols.zeroDigit
    val digits = buildString(10) { for (i in 0..9) append((zero.code + i).toChar()) }
    return UsageLabels(
        stringResource(Res.string.quota_compact_session),
        stringResource(Res.string.quota_compact_week),
        stringResource(Res.string.quota_compact_day),
        stringResource(Res.string.quota_compact_hour),
        stringResource(Res.string.quota_compact_minute),
        decimalSeparator = symbols.decimalSeparator.toString(),
        digits = digits,
        groupingSeparator = symbols.groupingSeparator.toString(),
    )
}
