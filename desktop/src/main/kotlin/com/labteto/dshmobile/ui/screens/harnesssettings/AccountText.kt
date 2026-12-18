package com.labteto.dshmobile.ui.screens.harnesssettings

import android.content.Context
import com.labteto.dshmobile.core.account.AccountNotice
import java.time.Instant
import java.time.OffsetDateTime

internal fun liveNotices(notices: List<AccountNotice>, now: Instant): List<AccountNotice> =
    notices.filter { notice ->
        val expires = parseInstant(notice.expiresAt)
        notice.expiresAt.isEmpty() || expires == null || expires.isAfter(now)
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
