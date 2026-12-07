package com.labteto.dshmobile.ui.screens.main

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.labteto.dshmobile.R
import com.labteto.dshmobile.core.wire.DshApiClient
import com.labteto.dshmobile.core.wire.RemoteStreamException
import com.labteto.dshmobile.core.wire.RemoteStreamMux
import com.labteto.dshmobile.core.wire.TerminalInputLedger
import com.labteto.dshmobile.core.wire.decodeFromJsonElement
import com.labteto.dshmobile.core.wire.dto.TerminalCreateRequest
import com.labteto.dshmobile.core.wire.dto.TerminalEnvironment
import com.labteto.dshmobile.core.wire.dto.TerminalFrame
import com.labteto.dshmobile.core.wire.dto.WebTerminalInfo
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.ui.components.DsButton
import com.labteto.dshmobile.ui.components.DsButtonSize
import com.labteto.dshmobile.ui.components.DsButtonVariant
import com.labteto.dshmobile.ui.components.DsDialog
import com.labteto.dshmobile.ui.components.DsIconButton
import com.labteto.dshmobile.ui.components.DsPill
import com.labteto.dshmobile.ui.components.EmptyHero
import com.labteto.dshmobile.ui.components.FeatherIcons
import com.labteto.dshmobile.ui.components.inkFieldFrame
import com.labteto.dshmobile.ui.components.rememberDsHaptics
import com.labteto.dshmobile.ui.theme.DsAnimations
import com.labteto.dshmobile.ui.theme.DsShapes
import com.labteto.dshmobile.ui.theme.DsSizes
import com.labteto.dshmobile.ui.theme.DsSpacing
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

internal object DesktopTerminalFocus {
    @Volatile
    var active: Boolean = false
}

private sealed interface TerminalInputCommand {
    data class Data(val text: String) : TerminalInputCommand
    data class Resize(val cols: Int, val rows: Int) : TerminalInputCommand
}

/**
 * Full native Compose Desktop terminal panel backed by the harness `terminal/attach` duplex stream
 * (with `terminal/follow` legacy fallback and `terminal/retain` hold) and [DesktopTerminalEmulator].
 */
@Composable
internal fun TerminalPanel(store: SessionStore, state: PanelState, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val key = state.key
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var shellMenu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<String?>(null) }

    fun operation(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                busy = false
            }
        }
    }

    suspend fun refresh() {
        val api = store.apiForHost(key.host) ?: error(context.getString(R.string.common_offline))
        state.terminals = api.terminalList(key.sessionId).requireValue()
        state.shells = api.terminalShells(key.sessionId).requireValue()
        if (state.terminals.none { it.id == state.selectedTerminal }) {
            state.selectedTerminal = state.terminals.firstOrNull()?.id
        }
    }

    LaunchedEffect(key) { operation { refresh() } }
    val colors = DsTheme.colors
    val haptics = rememberDsHaptics()

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DsSpacing.xsmall),
        ) {
            Box {
                DsPill(
                    text = state.shells.firstOrNull { it.path == state.shellPath }?.name
                        ?: stringResource(R.string.terminal_shell),
                    selected = true,
                    onClick = { if (!busy) shellMenu = true },
                )
                DropdownMenu(shellMenu, { shellMenu = false }) {
                    state.shells.forEach { shell ->
                        DropdownMenuItem(
                            text = { Text(shell.name, color = colors.labelPrimary) },
                            onClick = {
                                haptics.selection()
                                state.shellPath = shell.path
                                shellMenu = false
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            DsIconButton(
                icon = Icons.Filled.Add,
                contentDescription = stringResource(R.string.terminal_new),
                onClick = {
                    operation {
                        val api = store.apiForHost(key.host) ?: error(context.getString(R.string.common_offline))
                        val info = api.terminalCreate(
                            key.sessionId,
                            TerminalCreateRequest(UUID.randomUUID().toString(), 100, 30, state.shellPath),
                        ).requireValue()
                        state.selectedTerminal = info.id
                        refresh()
                    }
                },
                enabled = !busy,
                tint = colors.accent,
            )
            DsIconButton(
                icon = FeatherIcons.RefreshCw,
                contentDescription = stringResource(R.string.common_retry),
                onClick = { operation { refresh() } },
                enabled = !busy,
                iconSize = 18.dp,
            )
        }

        if (state.terminals.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(DsSpacing.xsmall),
            ) {
                state.terminals.forEach { terminal ->
                    DsPill(
                        text = terminal.title,
                        selected = terminal.id == state.selectedTerminal,
                        onClick = { state.selectedTerminal = terminal.id },
                    )
                }
            }
        }

        if (busy) {
            LinearProgressIndicator(
                Modifier.fillMaxWidth(),
                color = colors.accent,
                trackColor = colors.borderL1,
            )
        }

        error?.let { message ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(DsShapes.code)
                    .background(colors.errorTertiary)
                    .border(1.dp, colors.errorBorder, DsShapes.code)
                    .padding(DsSpacing.medium),
                verticalArrangement = Arrangement.spacedBy(DsSpacing.xsmall),
            ) {
                Text(message, style = DsType.small13, color = colors.error, softWrap = true)
                DsButton(
                    text = stringResource(R.string.common_retry),
                    onClick = { operation { refresh() } },
                    enabled = !busy,
                    variant = DsButtonVariant.Outline,
                    size = DsButtonSize.Small,
                )
            }
        }

        val terminal = state.terminals.firstOrNull { it.id == state.selectedTerminal }
        if (terminal == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(DsSpacing.medium),
                ) {
                    EmptyHero(headline = stringResource(R.string.terminal_empty), subtitle = null, showPreview = false)
                    DsButton(
                        text = stringResource(R.string.terminal_new),
                        onClick = {
                            operation {
                                val api = store.apiForHost(key.host) ?: error(context.getString(R.string.common_offline))
                                val info = api.terminalCreate(
                                    key.sessionId,
                                    TerminalCreateRequest(UUID.randomUUID().toString(), 100, 30, state.shellPath),
                                ).requireValue()
                                state.selectedTerminal = info.id
                                refresh()
                            }
                        },
                        enabled = !busy,
                        variant = DsButtonVariant.Primary,
                    )
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    terminal.title,
                    style = DsType.rowTitle,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                DsIconButton(
                    icon = FeatherIcons.Edit3,
                    contentDescription = stringResource(R.string.common_rename),
                    onClick = { rename = terminal.title },
                    iconSize = 18.dp,
                )
                DsIconButton(
                    icon = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.common_close),
                    enabled = !busy,
                    onClick = {
                        operation {
                            store.apiForHost(key.host)?.terminalClose(key.sessionId, terminal.id)?.requireValue()
                                ?: error(context.getString(R.string.common_offline))
                            refresh()
                        }
                    },
                    iconSize = 18.dp,
                )
            }
            key(terminal.id) {
                DesktopTerminalScreen(store, key, terminal, Modifier.weight(1f))
            }
            rename?.let { title ->
                DsDialog(stringResource(R.string.common_rename), { if (!busy) rename = null }) {
                    TextField(
                        value = title,
                        onValueChange = { rename = it },
                        modifier = Modifier.fillMaxWidth().inkFieldFrame(),
                        singleLine = true,
                        label = { Text(stringResource(R.string.common_rename), style = DsType.caption11) },
                        textStyle = DsType.mono13,
                        colors = dialogTextFieldColors(),
                        shape = DsShapes.control,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
                        DsButton(
                            text = stringResource(R.string.common_save),
                            onClick = {
                                operation {
                                    store.apiForHost(key.host)?.terminalRename(key.sessionId, terminal.id, title)
                                        ?.requireValue()
                                        ?: error(context.getString(R.string.common_offline))
                                    rename = null
                                    refresh()
                                }
                            },
                            enabled = title.isNotBlank() && title.length <= 120 && !busy,
                            variant = DsButtonVariant.Primary,
                        )
                        DsButton(
                            text = stringResource(R.string.common_cancel),
                            onClick = { rename = null },
                            enabled = !busy,
                            variant = DsButtonVariant.Outline,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopTerminalScreen(
    store: SessionStore,
    key: ComposerKey,
    initial: WebTerminalInfo,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val connection by store.connectionState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var reconnect by remember { mutableIntStateOf(0) }
    var info by remember { mutableStateOf(initial) }
    var writable by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var focused by remember { mutableStateOf(false) }
    val attachmentId = remember(reconnect) { UUID.randomUUID().toString() }
    val input = remember { Channel<TerminalInputCommand>(128) }
    val emulator = remember(initial.id) {
        DesktopTerminalEmulator(
            initialCols = initial.cols.coerceAtLeast(40),
            initialRows = initial.rows.coerceAtLeast(12),
        )
    }
    val focusRequester = remember { FocusRequester() }
    val scrollState = rememberScrollState()
    val colors = DsTheme.colors

    DisposableEffect(input) {
        onDispose {
            DesktopTerminalFocus.active = false
            input.close()
        }
    }

    fun sendInput(data: String) {
        if (!writable || data.isEmpty()) return
        input.trySend(TerminalInputCommand.Data(data))
    }

    fun pasteFromClipboard() {
        val text = clipboard.getText()?.text ?: return
        if (text.isEmpty()) return
        val normalized = text.replace("\r\n", "\r").replace('\n', '\r')
        val payload = if (emulator.bracketedPaste) "\u001B[200~$normalized\u001B[201~" else normalized
        sendInput(payload)
    }

    LaunchedEffect(reconnect, connection, store.muxForHost(key.host)) {
        connected = false
        writable = false
        error = null
        while (input.tryReceive().isSuccess) { /* Discard stale input from prior attachment. */ }
        try {
            val api = store.apiForHost(key.host) ?: error(context.getString(R.string.common_offline))
            val mux = store.muxForHost(key.host) ?: error(context.getString(R.string.common_offline))
            val env = api.terminalEnvironment(key.sessionId).requireValue()
            val attached = attachDuplex(
                mux = mux,
                api = api,
                key = key,
                terminal = initial,
                env = env,
                emulator = emulator,
                input = input,
                onFrame = { frame, isWritable ->
                    if (frame.type == "snapshot") connected = true
                    frame.info?.let { info = it }
                    if (isWritable != null) writable = connected && info.state == "running" && isWritable
                },
                onInputRefused = { error = context.getString(R.string.panel_too_large) },
                gapMessage = context.getString(R.string.panel_changed),
            )
            if (!attached) {
                followLegacy(
                    mux = mux,
                    api = api,
                    key = key,
                    terminal = initial,
                    attachmentId = attachmentId,
                    env = env,
                    emulator = emulator,
                    input = input,
                    onFrame = { frame ->
                        if (frame.type == "snapshot") connected = true
                        frame.info?.let { info = it }
                        writable = connected && info.state == "running" && info.controllerId == attachmentId
                    },
                    isWritable = { writable },
                    onInputFailed = { message ->
                        writable = false
                        error = message
                    },
                    gapMessage = context.getString(R.string.panel_changed),
                    tooLargeMessage = context.getString(R.string.panel_too_large),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            connected = false
            writable = false
        }
    }

    // Hold the terminal open while this tab is mounted so the host doesn't idle-reap it.
    LaunchedEffect(initial.id, attachmentId, reconnect, connection, store.muxForHost(key.host)) {
        val mux = store.muxForHost(key.host) ?: return@LaunchedEffect
        try {
            mux.openStream(
                "terminal/retain",
                buildJsonObject {
                    put("sessionId", JsonPrimitive(key.sessionId))
                    put("id", JsonPrimitive(initial.id))
                },
            ).collect { /* Stream lifetime is the retention hold. */ }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    // Focus the terminal automatically when it becomes writable so the user can type right away.
    // Wait briefly so tab-switch / create-button pointer release and layout settle first.
    LaunchedEffect(initial.id, writable) {
        if (writable) {
            delay(60)
            runCatching { focusRequester.requestFocus() }
        }
    }

    val rev = emulator.revision
    val rendered = remember(rev, colors, focused, writable) {
        emulator.render(
            defaultFg = colors.labelPrimary,
            defaultBg = colors.codeBlockBg,
            cursorBg = colors.accent,
            cursorFg = colors.onAccent,
            showCursor = writable,
        )
    }

    LaunchedEffect(rev) {
        val nearBottom = scrollState.maxValue - scrollState.value <= 120
        if (nearBottom || rendered.isAltScreen) {
            scrollState.scrollTo(scrollState.maxValue)
        }
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
        if (!connected || !writable) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(DsShapes.code)
                    .background(colors.bgLayer2)
                    .border(1.dp, colors.borderL1, DsShapes.code)
                    .padding(
                        start = DsSpacing.medium,
                        end = DsSpacing.small,
                        top = DsSpacing.tiny,
                        bottom = DsSpacing.tiny,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (connected) stringResource(R.string.terminal_readonly) else stringResource(R.string.common_offline),
                    style = DsType.small13,
                    color = colors.labelSecondary,
                    modifier = Modifier.weight(1f),
                )
                DsButton(
                    text = stringResource(if (connected) R.string.terminal_control else R.string.common_retry),
                    onClick = { reconnect++ },
                    variant = DsButtonVariant.Outline,
                    size = DsButtonSize.Small,
                )
            }
        }
        if (info.state != "running") {
            val label = stringResource(if (info.state == "failed") R.string.common_error else R.string.chat_stopped) +
                (info.exitCode?.let { " ($it)" } ?: "")
            Text(label, style = DsType.small13, color = colors.labelSecondary, softWrap = true)
        }
        error?.let { Text(it, style = DsType.small13, color = colors.error, softWrap = true) }

        val textStyle = DsType.mono13
        val textMeasurer = rememberTextMeasurer()
        val cellMetrics = remember(textStyle) {
            val measured = textMeasurer.measure("MMMMMMMMMM", style = textStyle)
            val cw = (measured.size.width / 10f).coerceAtLeast(6f)
            val ch = measured.size.height.toFloat().coerceAtLeast(14f)
            cw to ch
        }

        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(DsShapes.code)
                .background(colors.codeBlockBg)
                .border(1.dp, if (focused) colors.accent else colors.borderL1, DsShapes.code)
                .onPreviewKeyEvent { event ->
                    val handled = handleTerminalKeyEvent(
                        event = event,
                        writable = writable,
                        onCopy = { clipboard.setText(AnnotatedString(emulator.plainText())) },
                        onPaste = { pasteFromClipboard() },
                        onSend = { sendInput(it) },
                    )
                    if (handled) runCatching { focusRequester.requestFocus() }
                    handled
                }
                .focusRequester(focusRequester)
                .onFocusChanged {
                    focused = it.hasFocus
                    DesktopTerminalFocus.active = it.hasFocus
                }
                .focusable()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        var pressPos: androidx.compose.ui.geometry.Offset? = null
                        while (true) {
                            // Observe on Final pass (after child SelectionContainer's Main pass) so
                            // clicking anywhere inside the terminal keeps keyboard focus here.
                            val event = awaitPointerEvent(PointerEventPass.Final)
                            when (event.type) {
                                PointerEventType.Press -> {
                                    pressPos = event.changes.firstOrNull()?.position
                                    runCatching { focusRequester.requestFocus() }
                                }
                                PointerEventType.Release -> {
                                    val start = pressPos
                                    val end = event.changes.firstOrNull()?.position
                                    pressPos = null
                                    val isClick = start == null || end == null || (end - start).getDistance() < 8f
                                    if (isClick) {
                                        runCatching { focusRequester.requestFocus() }
                                    }
                                }
                            }
                        }
                    }
                }
                .padding(horizontal = DsSpacing.small, vertical = DsSpacing.xsmall),
        ) {
            val density = LocalDensity.current
            val targetCols = remember(maxWidth, cellMetrics) {
                val widthPx = with(density) { maxWidth.toPx() }
                (widthPx / cellMetrics.first).toInt().coerceIn(20, 240)
            }
            val targetRows = remember(maxHeight, cellMetrics) {
                val heightPx = with(density) { maxHeight.toPx() }
                (heightPx / cellMetrics.second).toInt().coerceIn(6, 120)
            }
            LaunchedEffect(targetCols, targetRows, writable, connected) {
                if (!connected) return@LaunchedEffect
                delay(80)
                if (writable) {
                    input.trySend(TerminalInputCommand.Resize(targetCols, targetRows))
                }
            }

            SelectionContainer {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState),
                ) {
                    rendered.lines.forEach { line ->
                        Text(
                            text = line,
                            style = textStyle,
                            color = colors.labelPrimary,
                            softWrap = false,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        TerminalKeyRow(
            enabled = writable,
            onCopy = { clipboard.setText(AnnotatedString(emulator.plainText())) },
            onPaste = { pasteFromClipboard() },
            onSend = { data ->
                runCatching { focusRequester.requestFocus() }
                sendInput(data)
            },
        )
    }
}

private fun handleTerminalKeyEvent(
    event: KeyEvent,
    writable: Boolean,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onSend: (String) -> Unit,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val ctrl = event.isCtrlPressed
    val shift = event.isShiftPressed
    val alt = event.isAltPressed
    val meta = event.isMetaPressed

    // Ctrl+Shift+C copies visible terminal buffer; Ctrl+Shift+V / Ctrl+V pastes.
    if (ctrl && shift && !alt && !meta && event.key == Key.C) {
        onCopy()
        return true
    }
    if (((ctrl && shift) || (ctrl && !alt && !meta)) && event.key == Key.V) {
        if (writable) onPaste()
        return true
    }

    if (!writable) return false

    // Special non-character keys first.
    val mapped = when (event.key) {
        Key.Enter, Key.NumPadEnter -> "\r"
        Key.Backspace -> "\u007F"
        Key.Tab -> if (shift) "\u001B[Z" else "\t"
        Key.Escape -> "\u001B"
        Key.DirectionUp -> "\u001B[A"
        Key.DirectionDown -> "\u001B[B"
        Key.DirectionRight -> "\u001B[C"
        Key.DirectionLeft -> "\u001B[D"
        Key.MoveHome -> "\u001B[H"
        Key.MoveEnd -> "\u001B[F"
        Key.PageUp -> "\u001B[5~"
        Key.PageDown -> "\u001B[6~"
        Key.Delete -> "\u001B[3~"
        Key.Insert -> "\u001B[2~"
        Key.F1 -> "\u001BOP"
        Key.F2 -> "\u001BOQ"
        Key.F3 -> "\u001BOR"
        Key.F4 -> "\u001BOS"
        Key.F5 -> "\u001B[15~"
        Key.F6 -> "\u001B[17~"
        Key.F7 -> "\u001B[18~"
        Key.F8 -> "\u001B[19~"
        Key.F9 -> "\u001B[20~"
        Key.F10 -> "\u001B[21~"
        Key.F11 -> "\u001B[23~"
        Key.F12 -> "\u001B[24~"
        else -> null
    }
    if (mapped != null) {
        onSend(mapped)
        return true
    }

    // Ctrl+<letter> control codes (Ctrl+A = 0x01 .. Ctrl+Z = 0x1A).
    if (ctrl && !alt && !meta) {
        val ctrlByte = ctrlKeyToAscii(event.key)
        if (ctrlByte != null) {
            onSend(ctrlByte.toChar().toString())
            return true
        }
    }

    // Printable Unicode character (including Shift / IME / UTF-8).
    val cp = event.utf16CodePoint
    if (!ctrl && !meta && cp >= 0x20 && cp != 0xFFFF) {
        val text = String(Character.toChars(cp))
        onSend(if (alt) "\u001B$text" else text)
        return true
    }
    return false
}

private fun ctrlKeyToAscii(key: Key): Int? = when (key) {
    Key.A -> 1
    Key.B -> 2
    Key.C -> 3
    Key.D -> 4
    Key.E -> 5
    Key.F -> 6
    Key.G -> 7
    Key.H -> 8
    Key.I -> 9
    Key.J -> 10
    Key.K -> 11
    Key.L -> 12
    Key.M -> 13
    Key.N -> 14
    Key.O -> 15
    Key.P -> 16
    Key.Q -> 17
    Key.R -> 18
    Key.S -> 19
    Key.T -> 20
    Key.U -> 21
    Key.V -> 22
    Key.W -> 23
    Key.X -> 24
    Key.Y -> 25
    Key.Z -> 26
    Key.LeftBracket -> 27
    Key.Backslash -> 28
    Key.RightBracket -> 29
    else -> null
}

@Composable
private fun TerminalKeyRow(
    enabled: Boolean,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onSend: (String) -> Unit,
) {
    val haptics = rememberDsHaptics()
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(bottom = DsSpacing.tiny),
        horizontalArrangement = Arrangement.spacedBy(DsSpacing.xsmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TerminalKey(stringResource(R.string.ink_files_key_tab), enabled) { haptics.tap(); onSend("\t") }
        TerminalKey(stringResource(R.string.ink_files_key_esc), enabled) { haptics.tap(); onSend("\u001B") }
        TerminalKey(stringResource(R.string.ink_files_key_up), enabled) { haptics.tap(); onSend("\u001B[A") }
        TerminalKey(stringResource(R.string.ink_files_key_down), enabled) { haptics.tap(); onSend("\u001B[B") }
        TerminalKey(stringResource(R.string.ink_files_key_ctrl_c), enabled) { haptics.tap(); onSend("\u0003") }
        TerminalKey(stringResource(R.string.ink_files_clear_terminal), enabled) { haptics.tap(); onSend("\u000C") }
        TerminalKey(stringResource(R.string.common_copy), enabled = true) { haptics.tap(); onCopy() }
        TerminalKey("Paste", enabled) { haptics.tap(); onPaste() }
        TerminalKey(stringResource(R.string.ink_files_send_enter), enabled, primary = true) {
            haptics.confirm()
            onSend("\r")
        }
    }
}

@Composable
private fun TerminalKey(
    label: String,
    enabled: Boolean,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = DsTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) DsAnimations.Scale.pressed else DsAnimations.Scale.normal,
        animationSpec = DsAnimations.pressScale,
        label = "keyScale",
    )
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .heightIn(min = DsSizes.chip)
            .alpha(if (enabled) 1f else 0.45f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        shape = DsShapes.pillFull,
        color = if (primary) colors.brandPrimary else colors.bgLayer3,
        contentColor = if (primary) colors.onBrandPrimary else colors.labelSecondary,
        border = if (primary) null else BorderStroke(1.dp, colors.borderL2),
        interactionSource = interaction,
    ) {
        Box(Modifier.padding(horizontal = DsSpacing.medium), contentAlignment = Alignment.Center) {
            Text(label, style = DsType.mono12, maxLines = 1)
        }
    }
}

private val NO_DUPLEX = setOf(
    "gateway/method-unavailable",
    "gateway/invocation-unavailable",
    "gateway/arguments-invalid",
    "capability-unavailable",
)

private suspend fun attachDuplex(
    mux: RemoteStreamMux,
    api: DshApiClient,
    key: ComposerKey,
    terminal: WebTerminalInfo,
    env: TerminalEnvironment,
    emulator: DesktopTerminalEmulator,
    input: Channel<TerminalInputCommand>,
    onFrame: (TerminalFrame, Boolean?) -> Unit,
    onInputRefused: () -> Unit,
    gapMessage: String,
): Boolean = coroutineScope {
    val stream = mux.open("terminal/attach", api.terminalAttachArgs(key.sessionId, terminal.id))
    val ledger = TerminalInputLedger(env.maxInputBytes, env.maxBufferedBytes)
    var writable = false
    var cols = terminal.cols
    var rows = terminal.rows
    fun flush() {
        if (!writable) return
        for (command in ledger.drain()) {
            if (!stream.send(command)) error(gapMessage)
        }
    }
    var pump: Job? = null
    try {
        var outputSequence: Long? = null
        while (true) {
            val raw = try {
                stream.receive()
            } catch (e: RemoteStreamException) {
                if (outputSequence == null && !e.carrier && e.error.code in NO_DUPLEX) return@coroutineScope false
                throw e
            } ?: break
            val frame = decodeFromJsonElement(TerminalFrame.serializer(), raw)
            when (frame.type) {
                "snapshot" -> {
                    outputSequence = frame.sequence
                    ledger.window = frame.inputWindow
                    frame.info?.let {
                        cols = it.cols
                        rows = it.rows
                    }
                    writable = frame.writable == true && frame.info?.state == "running"
                    onFrame(frame, frame.writable == true)
                    emulator.resetAndWrite(cols, rows, frame.screen.orEmpty())
                    if (pump == null) {
                        pump = launch {
                            for (command in input) {
                                if (!writable) continue
                                val accepted = when (command) {
                                    is TerminalInputCommand.Data -> ledger.write(command.text)
                                    is TerminalInputCommand.Resize -> {
                                        val c = command.cols.coerceIn(2, env.maxCols)
                                        val r = command.rows.coerceIn(1, env.maxRows)
                                        if (c == cols && r == rows) {
                                            true
                                        } else {
                                            ledger.resize(c, r).also { ok ->
                                                if (ok) {
                                                    cols = c
                                                    rows = r
                                                    emulator.resize(c, r)
                                                }
                                            }
                                        }
                                    }
                                }
                                if (!accepted) onInputRefused() else flush()
                            }
                        }
                    }
                }
                "output" -> {
                    val next = frame.sequence ?: error(gapMessage)
                    val previous = outputSequence ?: error(gapMessage)
                    if (next != previous + 1) error(gapMessage)
                    outputSequence = next
                    emulator.write(frame.data.orEmpty())
                }
                "state" -> {
                    writable = frame.writable == true && frame.info?.state == "running"
                    onFrame(frame, frame.writable == true)
                    flush()
                }
                "ack" -> {
                    if (!ledger.acknowledge(frame.sequence ?: -1)) error(gapMessage)
                    if (frame.refusal != null) {
                        writable = false
                        onFrame(frame, false)
                    }
                    flush()
                }
            }
        }
        true
    } finally {
        pump?.cancel()
        stream.cancel()
    }
}

private suspend fun followLegacy(
    mux: RemoteStreamMux,
    api: DshApiClient,
    key: ComposerKey,
    terminal: WebTerminalInfo,
    attachmentId: String,
    env: TerminalEnvironment,
    emulator: DesktopTerminalEmulator,
    input: Channel<TerminalInputCommand>,
    onFrame: (TerminalFrame) -> Unit,
    isWritable: () -> Boolean,
    onInputFailed: (String?) -> Unit,
    gapMessage: String,
    tooLargeMessage: String,
) = coroutineScope {
    val pump = launch {
        for (command in input) {
            if (!isWritable()) continue
            try {
                when (command) {
                    is TerminalInputCommand.Data -> {
                        if (command.text.toByteArray(Charsets.UTF_8).size > env.maxInputBytes) {
                            error(tooLargeMessage)
                        }
                        api.terminalWrite(key.sessionId, terminal.id, attachmentId, command.text).requireValue()
                    }
                    is TerminalInputCommand.Resize -> {
                        val c = command.cols.coerceIn(2, env.maxCols)
                        val r = command.rows.coerceIn(1, env.maxRows)
                        api.terminalResize(key.sessionId, terminal.id, attachmentId, c, r).requireValue()
                        emulator.resize(c, r)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onInputFailed(e.message)
            }
        }
    }
    try {
        var sequence: Long? = null
        mux.openStream("terminal/follow", api.terminalFollowArgs(key.sessionId, terminal.id, attachmentId)).collect { raw ->
            val frame = decodeFromJsonElement(TerminalFrame.serializer(), raw)
            when (frame.type) {
                "snapshot" -> {
                    sequence = frame.sequence
                    val c = frame.info?.cols ?: terminal.cols
                    val r = frame.info?.rows ?: terminal.rows
                    emulator.resetAndWrite(c, r, frame.screen.orEmpty())
                }
                "output" -> {
                    val next = frame.sequence ?: error(gapMessage)
                    if (sequence == null || next != sequence!! + 1) error(gapMessage)
                    sequence = next
                    emulator.write(frame.data.orEmpty())
                }
            }
            onFrame(frame)
        }
    } finally {
        pump.cancel()
    }
}
