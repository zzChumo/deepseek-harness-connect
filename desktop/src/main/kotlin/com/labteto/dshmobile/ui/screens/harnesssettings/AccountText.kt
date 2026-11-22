package com.labteto.dshmobile.ui.screens.harnesssettings

import android.content.Context
import com.labteto.dshmobile.core.wire.dto.AccountBonus
import java.time.Instant
import java.time.OffsetDateTime

internal fun liveBonuses(bonuses: List<AccountBonus>, now: Instant): List<AccountBonus> =
    bonuses.filter { bonus ->
        val expires = parseInstant(bonus.expiresAt)
        bonus.expiresAt.isEmpty() || expires == null || expires.isAfter(now)
    }

private fun parseInstant(text: String): Instant? {
    if (text.isEmpty()) return null
    return runCatching { Instant.parse(text) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
}

internal fun copySensitive(context: Context, label: String, text: String) {
    runCatching {
        val clipboard = java.awt.Toolkit.getDefaultToolkit().systemClipboard
        clipboard.setContents(java.awt.datatransfer.StringSelection(text), null)
    }
}
