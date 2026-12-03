package com.labteto.dshmobile.ui.screens.main.preview

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.labteto.dshmobile.R
import com.labteto.dshmobile.ui.screens.main.PreviewTab

@Composable
internal fun MediaSurface(
    bytes: ByteArray,
    type: FileType,
    tab: PreviewTab,
    surface: PreviewSurface,
    actions: PreviewActions,
    modifier: Modifier = Modifier,
) {
    NoticeCard(
        icon = if (type.kind == PreviewKind.Video) PreviewIcons.Film else PreviewIcons.Music,
        title = stringResource(R.string.preview_cant_show_title),
        body = stringResource(R.string.preview_media_unsupported),
        modifier = modifier,
        action = { SaveCopyButton(actions) },
    )
}
