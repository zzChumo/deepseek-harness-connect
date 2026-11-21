package com.labteto.dshmobile.ui.input

import android.net.Uri
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipboardManager

fun Modifier.attachmentDropTarget(
    enabled: Boolean,
    onActiveChange: (Boolean) -> Unit,
    onDrop: (files: List<Uri>, text: String) -> Boolean,
): Modifier = this

fun clipboardFiles(clipboard: ClipboardManager, context: android.content.Context): List<Uri> = emptyList()
