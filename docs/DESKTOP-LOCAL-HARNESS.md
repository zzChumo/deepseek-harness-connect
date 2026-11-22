# Desktop local harness deployment — plan

Status: **in progress** on `dev`.

Implemented so far:
- `runtime/PortGuard.kt` — upstream `isPortFree` + `nextPort` + `firstFreePort`.
- `runtime/HarnessProcess.kt` — spawn `dsh web`, watch the readiness line, stop.
- `runtime/DesktopHarnessRuntime.kt` — `BuiltInHarness` impl: node provisioning (system →
  bundled → download), `npm install @deepseek-ai/dsh`, start/stop/restart, state flow; Linux
  branch enters a chroot rootfs via `pkexec chroot --userspec=<uid>:<gid>` and stops by pidfile.
- `runtime/NodeDownloader.kt` — pinned Node 24.22.3, nodejs.org dist URL, Windows zip download.
- `runtime/DesktopRuntimeStubs.kt` — `BuiltInHarnessHost` wired to the runtime.
- `ui/screens/runtime/DesktopRuntimeStubs.kt` — real `BuiltInHarnessCard` + set-up trigger.

Remaining:
- `RuntimeControlPage` minimal control page (OpenControls / ShowLog).
- Packaging: NSIS bundle Node+harness; deb rootfs via debootstrap (and a `pkexec` polkit rule).

## Goal

Let the desktop app run its own DeepSeek Harness locally, the way the phone app runs a built-in
harness, instead of only connecting to an external one:

- **Windows**: deploy the harness under the install directory; prefer the system's Node, fall back
  to a downloaded Node, then to a bundled one.
- **Linux**: run the harness inside a `chroot`, entered through `pkexec` (root).
- **Port**: reuse the upstream occupancy logic (bind-test `127.0.0.1:<port>` + `PortInUse` →
  `UseOtherPort` / `nextPort`). No fixed 13080 fallback.
- **UI**: a "Local harness" card on the Connect screen (Start / Stop / port / state).

## Facts established from the repo

From `app/src/test/resources/runtime/release-2026.11.15-1.manifest.json` (the phone's runtime):

- harness npm package: **`@deepseek-ai/dsh`**, tested version `0.2.2-rc.1`
- Node: **24.22.3** (home `/opt/node` in the phone rootfs)
- entrypoint: `/usr/local/bin/dsh`
- readiness line prefix: `dsh web: http://127.0.0.1:`  → the app parses the token + port from it
- launch command (phone, inside proot): `… dsh web --no-open --port <N>`
- default port **3080** (`ConnectController.DEFAULT_PORT`)

The phone's runtime artifacts (`sorsama/dsh-mobile-runtime` releases) are **aarch64 Android
rootfs + proot** and cannot be reused on desktop. Desktop needs its own runtime provisioning.

## Architecture (proposed)

One platform-agnostic contract, two platform impls, wired into the existing `BuiltInHarness`
port (`sharedUi …/connect/ConnectPorts.kt`):

```
DesktopHarnessRuntime            (new, desktop module)
 ├── port guard  = upstream isPortFree (ServerSocket bind 127.0.0.1 + SO_REUSEADDR)
 ├── launch      = spawn "dsh web --no-open --port N", read stdout for the readiness line
 ├── stop        = terminate the child process tree
 ├── state       = BuiltInHarnessState (NotInstalled / Stopped / Starting / Running / Failed)
 └── install     = provision node + @deepseek-ai/dsh under the app data / install dir

WindowsDesktopHarness  : node (system → downloaded → bundled) + "npm install @deepseek-ai/dsh"
                         under $INSTDIR; run via node harness/bin/dsh.js
LinuxChrootHarness     : amd64 rootfs + node + @deepseek-ai/dsh; pkexec chroot <rootfs> dsh web …
```

The Connect screen's "Local harness" card reuses the shared UI the phone already draws for its
built-in harness (`BuiltInHarnessCard` / `RuntimeControlPage` / `RuntimeSetupPage` in
`:sharedUi`), so desktop gets the same visuals with a desktop `BuiltInHarnessHost`.

## Open decisions (blocking implementation)

1. **Linux rootfs source** — the phone ships a signed aarch64 rootfs; there is no equivalent amd64
   artifact we can point at yet. Options: (a) build one at packaging time with `debootstrap trixie`
   + node 24 + `@deepseek-ai/dsh`; (b) publish/fetch a prebuilt amd64 tarball; (c) something else.
2. **Windows "bundled" fallback size** — bundling Node 24 + the harness's `node_modules` into the
   NSIS installer adds roughly 150–250 MB. Acceptable, or keep bundling out and only do
   system-node → download?
3. **Build order** — implement Windows first (no root, testable here), then Linux chroot.
