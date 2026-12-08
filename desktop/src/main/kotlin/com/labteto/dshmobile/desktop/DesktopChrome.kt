package com.labteto.dshmobile.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.labteto.dshmobile.connection.AppSettings
import com.sun.jna.Platform as JnaPlatform
import com.labteto.dshmobile.connection.HostsStore
import com.labteto.dshmobile.ui.theme.AccentPalette
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DshTheme
import com.labteto.dshmobile.ui.theme.FontSizeOption
import com.labteto.dshmobile.ui.theme.HapticStrength
import com.labteto.dshmobile.ui.theme.ThemeCustomization
import com.labteto.dshmobile.ui.theme.ThemePreference
import com.labteto.dshmobile.ui.theme.resolveCustomAccent
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.Rectangle

/**
 * The Windows port's own window chrome.
 *
 * The Android app never had to care, but on Windows the OS-drawn caption bar is a fixed light strip
 * with fixed-size buttons. The owner asked for the caption to follow the app palette, for the
 * window buttons to be a little larger, for them to show a hover background, and for "maximise" to
 * fill the *work area* rather than the whole screen (a taskbar-covering window is not what a
 * windowed app means by maximise). So the window is undecorated and this file draws the caption:
 *
 *  - background = `DsTheme.colors.bgBase`, i.e. the same colour as the screens below;
 *  - icon + name on the left; three 54x38dp buttons on the right, with hover shading;
 *  - glyphs drawn here (not Material icons) so minimise, maximise/restore and close stay on the same
 *    optical baseline whatever the icon set's padding happens to be;
 *  - maximise/restore uses the screen's *maximum window bounds* (taskbar excluded), restoring the
 *    previous bounds on toggle;
 *  - dragging the strip moves the window, double-click toggles maximise, and thin invisible handles
 *    on the edges restore the resize borders an undecorated window loses.
 */
@Composable
internal fun WindowChrome(
    window: ComposeWindow,
    title: String,
    onClose: () -> Unit,
    content: @Composable () -> Unit,
) {
    val customization = chromeThemeCustomization()
    DshTheme(customization = customization) {
        val colors = DsTheme.colors
        // On Windows the caption is additionally handed to the window manager (see
        // WindowsNativeChrome): native move/snap, native maximise/restore and the Windows 11
        // snap-layouts flyout. The Compose chrome stays fully wired underneath: when the hook is
        // active the OS consumes those events first, and if it is ever not active the drawn
        // caption's own drag/buttons still work. Nothing here is switched off by installing the
        // hook.
        val isWindows = JnaPlatform.isWindows()
        val isLinux = JnaPlatform.isLinux()
        var nativeChromeInstalled by remember { mutableStateOf(false) }
        var maximized by remember {
            mutableStateOf(window.extendedState and Frame.MAXIMIZED_BOTH != 0)
        }
        var normalBounds by remember { mutableStateOf<Rectangle?>(null) }
        var nativeHoverCode by remember { mutableStateOf(WindowsNativeChrome.HTCLIENT) }
        val captionHeight = 42.dp

        fun applyLinuxUnmaximize(target: Rectangle) {
            maximized = false
            runCatching { window.extendedState = window.extendedState and Frame.MAXIMIZED_BOTH.inv() }
            LinuxX11WindowMoveResize.setMaximized(window, false)
            runCatching { window.bounds = target }
            // GNOME/Mutter processes _NET_WM_STATE_REMOVE asynchronously over XWayland and can
            // ignore an XMoveResizeWindow sent in the same frame; re-apply once Mutter finishes.
            val timer = javax.swing.Timer(90) {
                if (!maximized) {
                    val work = currentWorkArea(window)
                    val stillFull = (window.extendedState and Frame.MAXIMIZED_BOTH != 0) ||
                        (window.width >= work.width - 8 && window.height >= work.height - 8)
                    if (stillFull) {
                        runCatching { window.extendedState = window.extendedState and Frame.MAXIMIZED_BOTH.inv() }
                        LinuxX11WindowMoveResize.setMaximized(window, false)
                        runCatching { window.bounds = target }
                    }
                }
            }
            timer.isRepeats = false
            timer.start()
        }

        fun toggleMaximize() {
            // Windows: use the native maximise so the frame really is maximised (drag-restore,
            // snap and the taskbar all agree).
            if (isWindows && WindowsNativeChrome.toggleMaximize()) return
            val work = currentWorkArea(window)
            val currentlyMaximized = maximized ||
                (window.extendedState and Frame.MAXIMIZED_BOTH != 0) ||
                (isLinux && window.width >= work.width - 8 && window.height >= work.height - 8)
            if (!currentlyMaximized) {
                val b = window.bounds
                if (isReasonableWindowedBounds(b, work)) {
                    normalBounds = b
                }
                maximized = true
                if (isLinux) {
                    runCatching { window.extendedState = window.extendedState or Frame.MAXIMIZED_BOTH }
                    if (!LinuxX11WindowMoveResize.setMaximized(window, true)) {
                        runCatching { window.bounds = work }
                    }
                } else {
                    window.bounds = work
                }
            } else {
                val target = safeRestoredBounds(window, normalBounds, work)
                if (isLinux) {
                    applyLinuxUnmaximize(target)
                } else {
                    window.extendedState = window.extendedState and Frame.MAXIMIZED_BOTH.inv()
                    window.bounds = target
                    maximized = false
                }
            }
        }

        // Dragging a maximised caption restores the window the way a native title bar does: the
        // restored window keeps the pointer over roughly the same relative spot on the caption,
        // the maximise glyph flips back to maximise, and the drag continues from there.
        fun restoreForDrag(pointerX: Int, pointerY: Int) {
            if (!maximized && (window.extendedState and Frame.MAXIMIZED_BOTH == 0)) return
            if (isWindows && WindowsNativeChrome.isMaximized()) {
                WindowsNativeChrome.toggleMaximize()
            }
            val work = currentWorkArea(window)
            val restored = safeRestoredBounds(window, normalBounds, work)
            val width = window.width.takeIf { it > 0 } ?: 1
            val ratio = ((pointerX - window.x).toFloat() / width.toFloat()).coerceIn(0.03f, 0.97f)
            val captionOffset = (pointerY - window.y).coerceIn(0, 42)
            val placed = clampToScreens(
                pointerX - (restored.width * ratio).toInt(),
                pointerY - captionOffset,
                restored.width,
                restored.height,
            )
            val target = Rectangle(placed.x, placed.y, restored.width, restored.height)
            if (isLinux) {
                applyLinuxUnmaximize(target)
            } else {
                window.extendedState = window.extendedState and Frame.MAXIMIZED_BOTH.inv()
                window.bounds = target
                maximized = false
            }
        }

        // An undecorated window can end up without AWT keyboard focus, and a text field that has
        // Compose focus still cannot be typed into without it. Only a real pointer *press* inside
        // the window asks for AWT focus: hover must never do it, and nothing here may run because
        // the app happened to render a frame (on Wayland/XWayland an activation request from a
        // background window steals focus from whatever the user is actually typing into).
        //
        // The focus listener logs a short stack with every gain, so a focus steal in the wild can
        // be attributed (AWT activation vs. one of this port's own calls).
        androidx.compose.runtime.DisposableEffect(window) {
            val disposeXimBridge = LinuxXimSpotBridge.install(window)
            val minSize = if (isWindows) java.awt.Dimension(900, 560) else java.awt.Dimension(720, 480)
            runCatching { window.minimumSize = minSize }

            val focusListener = object : java.awt.event.WindowFocusListener {
                override fun windowGainedFocus(event: java.awt.event.WindowEvent) {
                    DesktopRuntime.logEvent("window focus gained | ${focusCallSite()}")
                }

                override fun windowLostFocus(event: java.awt.event.WindowEvent) {
                    DesktopRuntime.logEvent("window focus lost")
                }
            }
            val stateListener = java.awt.event.WindowStateListener { event ->
                val isMax = (isWindows && WindowsNativeChrome.isMaximized()) ||
                    (event.newState and Frame.MAXIMIZED_BOTH != 0)
                maximized = isMax
            }
            val componentListener = object : java.awt.event.ComponentAdapter() {
                private fun syncBounds() {
                    val work = currentWorkArea(window)
                    val extMax = (window.extendedState and Frame.MAXIMIZED_BOTH != 0) ||
                        (isWindows && WindowsNativeChrome.isMaximized())
                    if (extMax) {
                        maximized = true
                    } else {
                        val b = window.bounds
                        if (isReasonableWindowedBounds(b, work)) {
                            normalBounds = b
                            if (isLinux && maximized) maximized = false
                        }
                    }
                }
                override fun componentResized(e: java.awt.event.ComponentEvent?) = syncBounds()
                override fun componentMoved(e: java.awt.event.ComponentEvent?) = syncBounds()
            }
            window.addWindowFocusListener(focusListener)
            window.addWindowStateListener(stateListener)
            window.addComponentListener(componentListener)
            onDispose {
                window.removeWindowFocusListener(focusListener)
                window.removeWindowStateListener(stateListener)
                window.removeComponentListener(componentListener)
                disposeXimBridge()
            }
        }

        // Windows: install the native hit-test hook and mirror the window's own maximise state
        // (snap, Win+Up, double-click and the caption buttons all change it without Compose being
        // in the loop), so the glyph, DWM corners and layout state follow the system.
        LaunchedEffect(window) {
            if (!isWindows) return@LaunchedEffect
            WindowsNativeChrome.setHoverListener { code -> nativeHoverCode = code }
            // Wait briefly for Skiko's child HWND to attach, then install both parent and child hooks.
            kotlinx.coroutines.delay(100)
            val ok = WindowsNativeChrome.install(window)
            nativeChromeInstalled = ok
            if (ok) {
                runCatching { window.undecoratedResizerThickness = 0.dp }
            }
            DesktopRuntime.logEvent("native chrome: install result=$ok")
            while (true) {
                // AWT/Skiko can re-create peers or child canvases; keep the hooks attached.
                WindowsNativeChrome.ensureHook()
                val nativeMaximized = WindowsNativeChrome.isMaximized() ||
                    (window.extendedState and Frame.MAXIMIZED_BOTH != 0)
                if (nativeMaximized != maximized) maximized = nativeMaximized
                kotlinx.coroutines.delay(200)
            }
        }

        // Windows 11 draws system-cornered windows; ask DWM for that treatment, and drop it while
        // this port's maximise fills the work area (a native maximised window is square). Older
        // Windows versions ignore the request and keep the square undecorated frame.
        LaunchedEffect(window, maximized) {
            kotlinx.coroutines.delay(120)
            WindowsWindowEffects.applyRoundedCorners(window, rounded = !maximized)
        }

        // The window manager paints the frame itself; give it the app background so a resize or a
        // maximise does not flash white behind the composition.
        LaunchedEffect(customization) {
            runCatching { window.background = java.awt.Color(colors.bgBase.toArgb(), true) }
        }

        Box(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(
                            androidx.compose.ui.input.pointer.PointerEventPass.Initial
                        )
                        // Press only: a hover/move event must not be able to pull focus back to the
                        // app while the person is typing in another window.
                        if (event.type == androidx.compose.ui.input.pointer.PointerEventType.Press &&
                            !window.isFocused
                        ) {
                            DesktopRuntime.logEvent("pointer press requests window focus | ${focusCallSite()}")
                            runCatching { window.requestFocus() }
                        }
                    }
                }
            },
        ) {
            Column(Modifier.fillMaxSize().background(colors.bgBase)) {
                CaptionBar(
                    window = window,
                    title = title,
                    maximized = maximized,
                    height = captionHeight,
                    onMinimize = { runCatching { window.extendedState = window.extendedState or Frame.ICONIFIED } },
                    onToggleMaximize = ::toggleMaximize,
                    onRestoreFromMaximized = ::restoreForDrag,
                    nativeChrome = isWindows,
                    nativeHoverCode = nativeHoverCode,
                    onClose = onClose,
                )
                Box(Modifier.weight(1f)) {
                    com.labteto.dshmobile.ui.components.DesktopOverlayHostScope {
                        content()
                    }
                }
            }
            if (!nativeChromeInstalled) {
                ResizeHandles(window, maximized, Modifier.fillMaxSize())
            }
        }
    }
}

/** Reads the persisted appearance so the caption uses the same palette as the screens below it. */
@Composable
private fun chromeThemeCustomization(): ThemeCustomization {
    val hostsStore = remember { DesktopGraph.get(HostsStore::class.java) }
    val settings by hostsStore.settings.collectAsState(initial = AppSettings())
    return remember(settings) {
        ThemeCustomization(
            preference = ThemePreference.of(settings.themePreference),
            accent = AccentPalette.of(settings.themeAccent),
            customAccent = resolveCustomAccent(settings.themeAccent, settings.themeCustomAccent),
            amoled = settings.amoledBlack,
            // AppRoot applies the user's FontSizeOption inside the client area; keep Default here
            // so nested DshTheme does not square fontSize.scale (scale^2).
            fontSize = FontSizeOption.Default,
            haptics = settings.hapticsEnabled,
            hapticStrength = HapticStrength.of(settings.hapticStrength),
        )
    }
}

/** The mouse position in AWT/screen coordinates, or null when no pointer is available (headless). */
private fun screenPointer(): java.awt.Point? = runCatching {
    java.awt.MouseInfo.getPointerInfo()?.location
}.getOrNull()

/**
 * Keeps at least [visibleMargin] pixels of the window inside the union of all screens, and the
 * caption's vertical band on-screen, so a drag can never make the window unreachable.
 */
private fun clampToScreens(x: Int, y: Int, width: Int, height: Int): java.awt.Point {
    val devices = runCatching {
        java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
    }.getOrNull().orEmpty()
    if (devices.isEmpty()) return java.awt.Point(x, y)
    var union = devices.first().defaultConfiguration.bounds
    devices.drop(1).forEach { union = union.union(it.defaultConfiguration.bounds) }
    val visibleMargin = 120
    val minX = union.x - width + visibleMargin
    val maxX = union.x + union.width - visibleMargin
    val minY = union.y
    val maxY = union.y + union.height - 40
    return java.awt.Point(
        x.coerceIn(minX, maxX),
        y.coerceIn(minY, maxY),
    )
}

/** Short call-site note for the focus log: who asked for the window to be activated. */
private fun focusCallSite(): String = Thread.currentThread().stackTrace
    .drop(2)
    .take(10)
    .joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }


private enum class CaptionGlyph { Minimize, Maximize, Restore, Close }

@Composable
private fun CaptionBar(
    window: ComposeWindow,
    title: String,
    maximized: Boolean,
    height: Dp,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onRestoreFromMaximized: (pointerX: Int, pointerY: Int) -> Unit,
    nativeChrome: Boolean,
    nativeHoverCode: Int,
    onClose: () -> Unit,
) {
    val colors = DsTheme.colors
    // Dragging a window by accumulating Compose drag deltas is a feedback loop: each setLocation
    // moves the window under the pointer, which changes the next delta's frame of reference, so the
    // window jitters and the accumulated error can walk it off-screen. Track the *absolute* screen
    // pointer instead (MouseInfo and window bounds share AWT's coordinate space on every DPI) and
    // place the window at start + (pointer now - pointer then). The result is also clamped so the
    // caption can never be dragged out of every screen's reach.
    val currentMaximized by rememberUpdatedState(maximized)
    val currentOnRestoreFromMaximized by rememberUpdatedState(onRestoreFromMaximized)
    val currentOnToggleMaximize by rememberUpdatedState(onToggleMaximize)
    var startPointerX by remember { mutableStateOf(0) }
    var startPointerY by remember { mutableStateOf(0) }
    var startWindowX by remember { mutableStateOf(0) }
    var startWindowY by remember { mutableStateOf(0) }
    var pendingRestore by remember { mutableStateOf(false) }
    var nativeMoveActive by remember { mutableStateOf(false) }
    val isLinux = JnaPlatform.isLinux()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .background(colors.bgBase)
            // The drawn caption keeps its own drag and double-click handling. On Windows the
            // native hit-test hook makes the OS consume these first (so this never fires), but if
            // the hook is unavailable the drawn caption still drags the window; the two paths are
            // deliberately layered instead of switched.
            .pointerInput(window) {
                detectDragGestures(
                    onDragStart = {
                        nativeMoveActive = false
                        if (isLinux && !currentMaximized &&
                            LinuxX11WindowMoveResize.beginMoveResize(window, LinuxX11WindowMoveResize.MOVE)
                        ) {
                            nativeMoveActive = true
                            return@detectDragGestures
                        }
                        val pointer = screenPointer()
                        startPointerX = pointer?.x ?: 0
                        startPointerY = pointer?.y ?: 0
                        startWindowX = window.x
                        startWindowY = window.y
                        pendingRestore = currentMaximized
                    },
                    onDragEnd = { nativeMoveActive = false },
                    onDragCancel = { nativeMoveActive = false },
                    onDrag = { change, _ ->
                        if (nativeMoveActive) return@detectDragGestures
                        change.consume()
                        if (pendingRestore) {
                            // First movement off a maximised caption: restore, then keep dragging
                            // the now-windowed frame from where it landed.
                            pendingRestore = false
                            currentOnRestoreFromMaximized(startPointerX, startPointerY)
                            startWindowX = window.x
                            startWindowY = window.y
                        }
                        val pointer = screenPointer() ?: return@detectDragGestures
                        val targetX = startWindowX + (pointer.x - startPointerX)
                        val targetY = startWindowY + (pointer.y - startPointerY)
                        val clamped = clampToScreens(targetX, targetY, window.width, window.height)
                        if (window.x != clamped.x || window.y != clamped.y) {
                            window.setLocation(clamped.x, clamped.y)
                        }
                    },
                )
            }
            .pointerInput(window) {
                detectTapGestures(onDoubleTap = { currentOnToggleMaximize() })
            }
            .then(
                if (nativeChrome) {
                    // Windows: report the caption strip's pixel size for the hit-test hook.
                    Modifier.onGloballyPositioned { coordinates ->
                        WindowsNativeChrome.updateCaptionSize(
                            coordinates.size.width,
                            coordinates.size.height,
                        )
                    }
                } else {
                    Modifier
                }
            )
            .padding(start = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            color = colors.labelSecondary,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.offset(y = (-0.5).dp),
        )
        Spacer(Modifier.weight(1f))
        CaptionButton(
            glyph = CaptionGlyph.Minimize,
            description = "Minimise",
            closeStyle = false,
            onClick = onMinimize,
            nativeChrome = nativeChrome,
            nativeHoverCode = nativeHoverCode,
            hitCode = WindowsNativeChrome.HTMINBUTTON,
        )
        CaptionButton(
            glyph = if (maximized) CaptionGlyph.Restore else CaptionGlyph.Maximize,
            description = "Maximise",
            closeStyle = false,
            onClick = onToggleMaximize,
            nativeChrome = nativeChrome,
            nativeHoverCode = nativeHoverCode,
            hitCode = WindowsNativeChrome.HTMAXBUTTON,
        )
        CaptionButton(
            glyph = CaptionGlyph.Close,
            description = "Close",
            closeStyle = true,
            onClick = onClose,
            nativeChrome = nativeChrome,
            nativeHoverCode = nativeHoverCode,
            hitCode = WindowsNativeChrome.HTCLOSE,
        )
    }
}

@Composable
private fun CaptionButton(
    glyph: CaptionGlyph,
    description: String,
    closeStyle: Boolean,
    onClick: () -> Unit,
    nativeChrome: Boolean = false,
    nativeHoverCode: Int = 0,
    hitCode: Int = 0,
) {
    val colors = DsTheme.colors
    val currentOnClick by rememberUpdatedState(onClick)
    val interaction = remember { MutableInteractionSource() }
    val composeHovered by interaction.collectIsHoveredAsState()
    // With native chrome the caption is non-client, so Compose never sees the hover: the hit-test
    // hook forwards which button the pointer is over.
    val hovered = composeHovered || (nativeChrome && nativeHoverCode == hitCode)
    val background = when {
        closeStyle && hovered -> Color(0xFFC42B1C)
        hovered -> colors.hover
        else -> Color.Transparent
    }
    val tint = if (closeStyle && hovered) Color.White else colors.labelSecondary
    Box(
        modifier = Modifier
            .size(width = 54.dp, height = 38.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(background)
            // hoverable feeds the interaction source, which is what paints the hover shading;
            // the tap itself stays a plain gesture so the buttons show no ripple.
            .hoverable(interaction)
            .pointerInput(interaction) {
                detectTapGestures(onTap = { currentOnClick() })
            }
            .then(
                if (nativeChrome) {
                    Modifier.onGloballyPositioned { coordinates ->
                        val bounds = coordinates.boundsInWindow()
                        WindowsNativeChrome.updateButtonRect(
                            hitCode,
                            java.awt.Rectangle(
                                bounds.left.toInt(),
                                bounds.top.toInt(),
                                bounds.width.toInt(),
                                bounds.height.toInt(),
                            ),
                        )
                    }
                } else {
                    Modifier
                }
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        CaptionIcon(glyph, tint)
    }
}

/** Window glyphs drawn to a common 10dp optical grid so the three buttons line up. */
@Composable
private fun CaptionIcon(glyph: CaptionGlyph, color: Color) {
    val stroke = with(LocalDensity.current) { 1.2.dp.toPx() }
    Canvas(Modifier.size(18.dp)) {
        val unit = size.minDimension / 18f
        val left = 4f * unit
        val top = 4f * unit
        val side = 10f * unit
        val right = left + side
        val bottom = top + side
        val midX = left + side / 2f
        val midY = top + side / 2f
        when (glyph) {
            CaptionGlyph.Minimize -> drawLine(
                color = color,
                start = Offset(left, midY),
                end = Offset(right, midY),
                strokeWidth = stroke,
            )
            CaptionGlyph.Maximize -> drawRect(
                color = color,
                topLeft = Offset(left, top),
                size = Size(side, side),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
            )
            CaptionGlyph.Restore -> {
                // Two overlapping outlines: the back window peeks out by 3dp.
                val offset = 3f * unit
                drawRect(
                    color = color,
                    topLeft = Offset(left, top + offset),
                    size = Size(side - offset, side - offset),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
                )
                drawRect(
                    color = color,
                    topLeft = Offset(left + offset, top),
                    size = Size(side - offset, side - offset),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
                )
            }
            CaptionGlyph.Close -> {
                drawLine(color, Offset(left, top), Offset(right, bottom), strokeWidth = stroke)
                drawLine(color, Offset(right, top), Offset(left, bottom), strokeWidth = stroke)
            }
        }
    }
}

private enum class Edge(val x11Direction: Int, val awtCursor: Int) {
    Left(LinuxX11WindowMoveResize.SIZE_LEFT, java.awt.Cursor.W_RESIZE_CURSOR),
    Right(LinuxX11WindowMoveResize.SIZE_RIGHT, java.awt.Cursor.E_RESIZE_CURSOR),
    Top(LinuxX11WindowMoveResize.SIZE_TOP, java.awt.Cursor.N_RESIZE_CURSOR),
    Bottom(LinuxX11WindowMoveResize.SIZE_BOTTOM, java.awt.Cursor.S_RESIZE_CURSOR),
    TopLeft(LinuxX11WindowMoveResize.SIZE_TOPLEFT, java.awt.Cursor.NW_RESIZE_CURSOR),
    TopRight(LinuxX11WindowMoveResize.SIZE_TOPRIGHT, java.awt.Cursor.NE_RESIZE_CURSOR),
    BottomLeft(LinuxX11WindowMoveResize.SIZE_BOTTOMLEFT, java.awt.Cursor.SW_RESIZE_CURSOR),
    BottomRight(LinuxX11WindowMoveResize.SIZE_BOTTOMRIGHT, java.awt.Cursor.SE_RESIZE_CURSOR),
}

/** Usable logical work area on the monitor containing [window], excluding panels/taskbars. */
private fun currentWorkArea(window: ComposeWindow): Rectangle {
    val gc = runCatching { window.graphicsConfiguration }.getOrNull()
    if (gc != null) {
        val b = gc.bounds
        val insets = runCatching { java.awt.Toolkit.getDefaultToolkit().getScreenInsets(gc) }.getOrNull()
        val w = b.width - (insets?.left ?: 0) - (insets?.right ?: 0)
        val h = b.height - (insets?.top ?: 0) - (insets?.bottom ?: 0)
        if (w >= 400 && h >= 300) {
            return Rectangle(b.x + (insets?.left ?: 0), b.y + (insets?.top ?: 0), w, h)
        }
    }
    val maxBounds = runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }.getOrNull()
    if (maxBounds != null && maxBounds.width >= 400 && maxBounds.height >= 300) {
        return maxBounds
    }
    return Rectangle(0, 0, 1280, 800)
}

/**
 * True when [bounds] represents a genuine non-maximized window smaller than GNOME Mutter's ~80-85%
 * auto-maximize threshold in at least one axis.
 */
private fun isReasonableWindowedBounds(bounds: Rectangle, work: Rectangle): Boolean {
    if (bounds.width < 500 || bounds.height < 360) return false
    return bounds.width < (work.width * 0.90).toInt() || bounds.height < (work.height * 0.90).toInt()
}

private fun safeRestoredBounds(window: ComposeWindow, saved: Rectangle?, work: Rectangle): Rectangle {
    if (saved != null && isReasonableWindowedBounds(saved, work)) {
        val w = saved.width.coerceAtMost((work.width * 0.88).toInt()).coerceAtLeast(minOf(640, work.width))
        val h = saved.height.coerceAtMost((work.height * 0.88).toInt()).coerceAtLeast(minOf(480, work.height))
        val clamped = clampToScreens(saved.x, saved.y, w, h)
        return Rectangle(clamped.x, clamped.y, w, h)
    }
    // Keep default restored size comfortably under GNOME Mutter's auto-maximize area threshold (~80%).
    val w = minOf(1080, (work.width * 0.78).toInt()).coerceAtLeast(minOf(640, work.width))
    val h = minOf(760, (work.height * 0.78).toInt()).coerceAtLeast(minOf(480, work.height))
    val x = work.x + (work.width - w) / 2
    val y = work.y + (work.height - h) / 2
    return Rectangle(x, y, w, h)
}

@Composable
private fun ResizeHandles(window: ComposeWindow, maximized: Boolean, modifier: Modifier = Modifier) {
    // AWT window bounds (x, y, width, height) are in logical units (dp), matching window.minimumSize.
    val minWidth = if (JnaPlatform.isWindows()) 900 else 720
    val minHeight = if (JnaPlatform.isWindows()) 560 else 480
    if (maximized) return
    Box(modifier) {
        Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().width(6.dp)
            .resizeDrag(window, maximized, Edge.Left, minWidth, minHeight))
        Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(6.dp)
            .resizeDrag(window, maximized, Edge.Right, minWidth, minHeight))
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(6.dp)
            .resizeDrag(window, maximized, Edge.Top, minWidth, minHeight))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(6.dp)
            .resizeDrag(window, maximized, Edge.Bottom, minWidth, minHeight))
        Box(Modifier.align(Alignment.TopStart).size(12.dp)
            .resizeDrag(window, maximized, Edge.TopLeft, minWidth, minHeight))
        Box(Modifier.align(Alignment.TopEnd).size(12.dp)
            .resizeDrag(window, maximized, Edge.TopRight, minWidth, minHeight))
        Box(Modifier.align(Alignment.BottomStart).size(12.dp)
            .resizeDrag(window, maximized, Edge.BottomLeft, minWidth, minHeight))
        Box(Modifier.align(Alignment.BottomEnd).size(12.dp)
            .resizeDrag(window, maximized, Edge.BottomRight, minWidth, minHeight))
    }
}

private fun Modifier.resizeDrag(
    window: ComposeWindow,
    maximized: Boolean,
    edge: Edge,
    minWidth: Int,
    minHeight: Int,
): Modifier = this
    .pointerHoverIcon(PointerIcon(java.awt.Cursor.getPredefinedCursor(edge.awtCursor)))
    .pointerInput(window, edge, maximized) {
        if (maximized) return@pointerInput
        val isLinux = JnaPlatform.isLinux()
        var startX = 0
        var startY = 0
        var startW = 0
        var startH = 0
        var startPointerX = 0
        var startPointerY = 0
        var active = false
        var nativeResizeActive = false
        detectDragGestures(
            onDragStart = {
                nativeResizeActive = false
                if (isLinux && LinuxX11WindowMoveResize.beginMoveResize(window, edge.x11Direction)) {
                    nativeResizeActive = true
                    active = false
                    return@detectDragGestures
                }
                val pointer = screenPointer()
                if (pointer == null) {
                    active = false
                    return@detectDragGestures
                }
                startX = window.x
                startY = window.y
                startW = window.width
                startH = window.height
                startPointerX = pointer.x
                startPointerY = pointer.y
                active = true
            },
            onDragEnd = { active = false; nativeResizeActive = false },
            onDragCancel = { active = false; nativeResizeActive = false },
            onDrag = { change, _ ->
                if (nativeResizeActive || !active) return@detectDragGestures
                change.consume()
                val pointer = screenPointer() ?: return@detectDragGestures
                val dx = pointer.x - startPointerX
                val dy = pointer.y - startPointerY
                var x = startX
                var y = startY
                var w = startW
                var h = startH
                when (edge) {
                    Edge.Left, Edge.TopLeft, Edge.BottomLeft -> {
                        w = (startW - dx).coerceAtLeast(minWidth)
                        x = startX + (startW - w)
                    }
                    Edge.Right, Edge.TopRight, Edge.BottomRight -> {
                        w = (startW + dx).coerceAtLeast(minWidth)
                    }
                    else -> Unit
                }
                when (edge) {
                    Edge.Top, Edge.TopLeft, Edge.TopRight -> {
                        h = (startH - dy).coerceAtLeast(minHeight)
                        y = startY + (startH - h)
                    }
                    Edge.Bottom, Edge.BottomLeft, Edge.BottomRight -> {
                        h = (startH + dy).coerceAtLeast(minHeight)
                    }
                    else -> Unit
                }
                window.setBounds(x, y, w, h)
            },
        )
    }
