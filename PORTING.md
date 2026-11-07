# Windows x86_64 port (DSH Connect) — working notes

## What this is
A Windows desktop port of **DSH Mobile** (Android, Kotlin + Jetpack Compose),
packaged as a single-file Windows installer named **DSH Connect**
(only the installer/shortcut name changes; the app itself stays DSH Mobile).

## Decisions from the owner (2026-11-08)
- Port is **staged**, and the final installer waits until the chat/workspace screens are in.
- Platform replacements approved:
  - LAN discovery: implement with **JmDNS** (was `NsdManager`).
  - PDF attachment preview: **Apache PDFBox**.
  - Web preview / embedded terminal: **JCEF** (heavy, later step).
  - Video/audio attachment preview: **cut**.
  - QR pairing: **cut**; pair screen keeps manual code entry only.
- Relay bearer tokens: encrypted with **Windows DPAPI via JNA**.
- Launcher: **javaw.exe shortcut** (verified; no jpackage/Launch4j).
- Installer: NSIS single-file, embeds Temurin JRE 17 x64. Verified pipeline in `packaging/`.

## Architecture
- `desktop/` — new Gradle module, Compose Multiplatform 1.7.3 desktop, Kotlin 2.0.21.
  - Reuses `:core` (KMP, JVM target) and the Android app's Kotlin sources. Only Android
    platform files are excluded; each has a desktop counterpart under `desktop/src/main/kotlin`.
  - Source staging: `desktop/build/reused-app-sources` (Sync task, exclusion list in
    `desktop/build.gradle.kts`).
  - `android/**`, `androidx/**`, `dagger/**`, `javax/inject/**` shims in the desktop source set
    give the reused sources their platform surface (Context, SharedPreferences, resources,
    activity-result pickers, Compose-only locals, etc.).
  - `com.labteto.dshmobile.desktop.DesktopGraph` replaces Hilt (reflection over `@Inject`
    constructors); `hiltViewModel()` is a thin wrapper over lifecycle's `viewModel`.
  - Resources: `desktop/tools/gen_desktop_res.py` reads `app/src/main/res` and generates
    `R.kt`, `DshResourceTables.kt`, `strings.json` (935 strings × 11 locales), fonts and the
    mascot bitmap. Rerun after Android resource changes: `python3 desktop/tools/gen_desktop_res.py`.
- `packaging/` — NSIS installer pipeline + bundled JRE (see its README).

## Status
- [x] **Stage 2: the whole app source tree now compiles for desktop**, including
      `ui/screens/main` (chat transcript, composer, details, drawers, dialogs, plugin manager).
      `:desktop:compileKotlin` is green; headless connect-screen render still green.
- [x] Real Windows installer built from the ported app:
      `packaging/out/DSH-Connect-Setup-0.19.2.exe` (104 MiB, PE32+ x64, bundled JRE 17,
      javaw shortcut with `-cp lib\*`). sha256 in `packaging/out/SHA256SUMS`.
- [x] DPAPI relay-token storage (JNA) implemented.
- [x] JmDNS LAN discovery implemented.
- [ ] PDFBox preview wiring (dependency added, desktop preview pane still text-only for PDF).
- [ ] JCEF web preview / embedded terminal (approved, heaviest item; placeholders in place).
- [ ] Hide the QR-scan entry on the pair screen (QR pairing was cut; the button is still drawn).
- [ ] Tray/single-instance/notifications polish; Windows hands-on test by the owner.
- [x] Window/installer icon = original `brand/deepseek-mobile.svg`, transparent background.
- [x] Windows bug: left drawer never painted. Cause: `ModalDrawerSheet(drawerState=…)` is the
      Android predictive-back overload; on Compose Desktop it stays at the closed offset even
      though `drawerState` flips (owner's `clicks.log` proved the click handler ran). Fix:
      desktop copy of `MainScreen.kt` (app file excluded) uses the plain `ModalDrawerSheet`
      overload. Shipped in installer `fix3`.
- [x] Request timing log `logs/net.log` (OkHttp interceptor) to attribute a slow first connect.
- [x] Custom window chrome (`DesktopChrome.kt`): undecorated window, caption background follows the
      app palette, 54x38dp minimise/maximise/close, double-click maximise, edge resize handles.
- [x] Transparent original icon everywhere; the shortcut icon file is versioned
      (`DSH-Connect-0.19.2.ico`) so Windows' icon cache cannot serve the old dark one, and the
      NSIS installer now carries `MUI_ICON`/`MUI_UNICON` from the same transparent icon.
- [x] Connection handshake diagnostics: desktop copy of `ConnectionManager` logs connect/mux/state/
      handshake-step/generation-failure lines to `logs/app.log` (shipped in `fix4`).
- [x] Confirmed on the owner's Windows 11 machine (density 1.25): connect completes in ~116 ms
      (remote.mux 101 in 64 ms). The earlier "cannot connect / very slow" was a stale build.
- [x] Caption fixes (fix6): hover shading (hoverable feeds the interaction source the background
      reads), glyphs drawn on a shared optical grid instead of Material icons, and maximise fills
      the screen work area (taskbar excluded) with restore-to-previous-bounds.
- [x] Root cause of the empty session drawer / "cannot start a session" (fix7): the SessionStore
      only kicks off its baseline (host streams + `session/list`) when it observes the connection
      transition into CONNECTED. Android builds the store at process start (Hilt into
      DshApplication) so it is subscribed in time; the port built it lazily on the main screen,
      i.e. after the socket was already up, so the transition was missed — connected socket, no
      `session/list` request at all, empty drawer, no chat. Fixed by constructing the store eagerly
      in `main()` before any connect; verified locally (`SessionStore eagerly constructed`, then
      `POST /api/session/list -> 200`, `modelCatalog -> 200`).
- [x] Session drawer, final fix (fix9): the Material3 `ModalNavigationDrawer` keeps anchored
      offsets that go stale when the window is resized (the owner's "wrong position after first
      maximise, normal only after clicking an item"). The desktop copy now draws the drawer itself:
      scrim + 90%-width sheet sliding in from the left, sized from the current layout on every
      compose, so maximise/restore/drag-resize can never leave it misplaced. Close via scrim tap or
      when a drawer entry navigates. Chat column has adaptive side padding (24–160 dp).
- [x] Caption mark/title optical alignment (fix8): mark 16 dp nudged +1 dp, 12 sp title with a
      16 sp line height nudged -0.5 dp.
- [ ] Open: the composer text field may not take keyboard focus on Windows. fix6 logs window
      focus gained/lost, pointer reactivation, and every AWT mouse press with `focused=` to
      `logs/app.log` for the next round (no such lines had arrived yet at the time of fix7).
- [x] Compose desktop module builds; headless render of the real `AppRoot` works
      (`docs/port-stage1-connect-screen.png`, task `:desktop:renderSmoke`).
- [x] Connect screen (manual / LAN / relay), Settings, pair-by-code, DI, resources, theme.
- [x] Installer pipeline verified (NSIS, PE32+ x64, embedded JRE); placeholder app only.
- [ ] Chat/workspace screens (stage 2): bring `ui/screens/main` in, replace Android graphics.
- [ ] JmDNS discovery implementation (dependency added; desktop signature already in place).
- [ ] PDFBox preview, JCEF web/terminal.
- [ ] DPAPI relay-token storage via JNA.
- [ ] Tray/notifications, single-instance; final installer with real app jar + icon.

## Build/verify commands (container is aarch64 Linux; no display)
```
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
/opt/gradle-8.13/bin/gradle :desktop:compileKotlin --no-daemon --configure-on-demand \
    -Pkotlin.compiler.execution.strategy=in-process
/opt/gradle-8.13/bin/gradle :desktop:renderSmoke --no-daemon --configure-on-demand \
    -Pkotlin.compiler.execution.strategy=in-process   # writes /tmp/dsh-desktop-smoke.png
```
Skiko software rendering needs `libgl1` installed. The render runs on the AWT event thread
(lifecycle registry requires it).
