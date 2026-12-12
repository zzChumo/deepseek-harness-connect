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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
        val nativeHoverCode = remember { mutableIntStateOf(WindowsNativeChrome.HTCLIENT) }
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
                    val work = WindowBounds.currentWorkArea(window)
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
            val work = WindowBounds.currentWorkArea(window)
            val currentlyMaximized = maximized ||
                (window.extendedState and Frame.MAXIMIZED_BOTH != 0) ||
                (isLinux && window.width >= work.width - 8 && window.height >= work.height - 8)
            if (!currentlyMaximized) {
                val b = window.bounds
                if (WindowBounds.isReasonableWindowedBounds(b, work)) {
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
                val target = WindowBounds.safeRestoredBounds(normalBounds, work)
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
            val work = WindowBounds.currentWorkArea(window)
            val restored = WindowBounds.safeRestoredBounds(normalBounds, work)
            val width = window.width.takeIf { it > 0 } ?: 1
            val ratio = ((pointerX - window.x).toFloat() / width.toFloat()).coerceIn(0.03f, 0.97f)
            val captionOffset = (pointerY - window.y).coerceIn(0, 42)
            val placed = WindowBounds.clampToScreens(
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
            DesktopWindowFocus.register(window)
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
                if (isWindows) WindowsNativeChrome.ensureHook(forceEnumChildren = false)
                val isMax = (isWindows && WindowsNativeChrome.isMaximized()) ||
                    (event.newState and Frame.MAXIMIZED_BOTH != 0)
                maximized = isMax
            }
            val componentListener = object : java.awt.event.ComponentAdapter() {
                private fun syncBounds() {
                    if (isWindows) WindowsNativeChrome.ensureHook(forceEnumChildren = false)
                    val work = WindowBounds.currentWorkArea(window)
                    val extMax = (window.extendedState and Frame.MAXIMIZED_BOTH != 0) ||
                        (isWindows && WindowsNativeChrome.isMaximized())
                    if (extMax) {
                        maximized = true
                    } else {
                        val b = window.bounds
                        if (WindowBounds.isReasonableWindowedBounds(b, work)) {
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
            val secondaryMouseLogger = java.awt.event.AWTEventListener { awtEvent ->
                val me = awtEvent as? java.awt.event.MouseEvent ?: return@AWTEventListener
                if (me.id != java.awt.event.MouseEvent.MOUSE_PRESSED &&
                    me.id != java.awt.event.MouseEvent.MOUSE_RELEASED &&
                    me.id != java.awt.event.MouseEvent.MOUSE_CLICKED
                ) {
                    return@AWTEventListener
                }
                val isSecondary = me.button == java.awt.event.MouseEvent.BUTTON3 ||
                    me.isPopupTrigger ||
                    (me.modifiersEx and java.awt.event.InputEvent.BUTTON3_DOWN_MASK) != 0
                if (!isSecondary) return@AWTEventListener
                val src = me.component ?: return@AWTEventListener
                if (src !== window && javax.swing.SwingUtilities.getWindowAncestor(src) !== window) {
                    return@AWTEventListener
                }
                val kind = when (me.id) {
                    java.awt.event.MouseEvent.MOUSE_PRESSED -> "PRESSED"
                    java.awt.event.MouseEvent.MOUSE_RELEASED -> "RELEASED"
                    else -> "CLICKED"
                }
                val focusOwner = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
                DesktopRuntime.logEvent(
                    "[sec-awt] $kind btn=${me.button} mod=${me.modifiersEx} popup=${me.isPopupTrigger} " +
                        "winFocused=${window.isFocused} focusOwner=${focusOwner?.javaClass?.simpleName} " +
                        "src=${src.javaClass.simpleName} (${me.x},${me.y})",
                )
            }
            java.awt.Toolkit.getDefaultToolkit().addAWTEventListener(
                secondaryMouseLogger,
                java.awt.AWTEvent.MOUSE_EVENT_MASK,
            )
            onDispose {
                runCatching { java.awt.Toolkit.getDefaultToolkit().removeAWTEventListener(secondaryMouseLogger) }
                window.removeWindowFocusListener(focusListener)
                window.removeWindowStateListener(stateListener)
                window.removeComponentListener(componentListener)
                disposeXimBridge()
                DesktopWindowFocus.unregister(window)
            }
        }

        // Windows: install the native hit-test hook and mirror the window's own maximise state
        // (snap, Win+Up, double-click and the caption buttons all change it without Compose being
        // in the loop), so the glyph, DWM corners and layout state follow the system.
        LaunchedEffect(window) {
            if (!isWindows) return@LaunchedEffect
            WindowsNativeChrome.setHoverListener { code -> nativeHoverCode.intValue = code }
            // Wait briefly for Skiko's child HWND to attach, then install both parent and child hooks.
            kotlinx.coroutines.delay(100)
            val ok = WindowsNativeChrome.install(window)
            nativeChromeInstalled = ok
            if (ok) {
                runCatching { window.undecoratedResizerThickness = 0.dp }
            }
            DesktopRuntime.logEvent("native chrome: install result=$ok")
            // Low-frequency fallback watchdog (2s) in case Skiko recreates a peer/child HWND
            // without triggering a window state/component event.
            while (true) {
                kotlinx.coroutines.delay(2_000)
                WindowsNativeChrome.ensureHook(forceEnumChildren = false)
                val nativeMaximized = WindowsNativeChrome.isMaximized() ||
                    (window.extendedState and Frame.MAXIMIZED_BOTH != 0)
                if (nativeMaximized != maximized) maximized = nativeMaximized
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
                        // app while the person is typing in another window. Check both window focus
                        // and AWT focusOwner so an undecorated frame whose inner SkiaLayer lost AWT
                        // focus (e.g. after a native FileDialog) recovers keyboard input on click.
                        if (event.type == androidx.compose.ui.input.pointer.PointerEventType.Press &&
                            DesktopWindowFocus.needsKeyboardFocus(window)
                        ) {
                            DesktopRuntime.logEvent("pointer press requests window focus | ${focusCallSite()}")
                            // Defer to the next EDT turn so requesting AWT focus cannot mutate Swing
                            // focus state synchronously while ComposeSceneMediator is mid-press.
                            java.awt.EventQueue.invokeLater {
                                DesktopWindowFocus.ensureKeyboardFocus(window, bringToFront = false)
                            }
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

/** Short call-site note for the focus log: who asked for the window to be activated. */
private fun focusCallSite(): String = Thread.currentThread().stackTrace
    .drop(2)
    .take(10)
    .joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }


private enum class CaptionGlyph { Minimize, Maximize, Restore, Close }

/**
 * The Windows 11 window corner radius (`DWMWCP_ROUND`) in effective pixels. The caption's trailing
 * inset uses it so a caption button's hover highlight can never reach the rounded window corner.
 */
private val WindowCornerRadius = 8.dp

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
    nativeHoverCode: State<Int>,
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
                        val pointer = WindowBounds.screenPointer()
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
                        val pointer = WindowBounds.screenPointer() ?: return@detectDragGestures
                        val targetX = startWindowX + (pointer.x - startPointerX)
                        val targetY = startWindowY + (pointer.y - startPointerY)
                        val clamped = WindowBounds.clampToScreens(targetX, targetY, window.width, window.height)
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
            // Windows 11 rounds the window itself (`DWMWCP_ROUND`, 8 effective pixels). A caption
            // button sitting flush with the right edge has its hover highlight sliced by that mask:
            // the close key's corners then read as a second, larger arc that is also cut flat,
            // visibly unlike the two keys beside it. The end inset is exactly that radius, so the
            // highlight's edge only touches the mask and never crosses it, and all three keys
            // rasterise the same 6dp corners. Everywhere else (Linux, or Windows without the native
            // hook) nothing rounds the window, so no inset is applied.
            .padding(start = 22.dp, end = if (nativeChrome) WindowCornerRadius else 0.dp),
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
    nativeHoverCode: State<Int>? = null,
    hitCode: Int = 0,
) {
    val colors = DsTheme.colors
    val currentOnClick by rememberUpdatedState(onClick)
    val interaction = remember { MutableInteractionSource() }
    val composeHovered by interaction.collectIsHoveredAsState()
    // With native chrome the caption is non-client, so Compose never sees the hover: the hit-test
    // hook forwards which button the pointer is over. Reading nativeHoverCode.value here keeps
    // hover recompositions isolated to the button instead of the whole WindowChrome.
    val hovered = composeHovered || (nativeChrome && nativeHoverCode?.value == hitCode)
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
