# Desktop port vs upstream 0.20.0 — adaptation plan

Upstream `ab5a0e4` (Release 0.20.0, merged into `main` as `85c1d6f`) restructured the UI:

- new `:sharedUi` KMP module (69 .kt: design system, moved screens, state holders)
  with 19 Compose Resources (fonts/drawables) under `sharedUi/src/commonMain/composeResources`
- `:app` keeps 145 UI files (the move is partial) and consumes `implementation(project(":sharedUi"))`
- 338 changed files, 53 renames between 75313ee and ab5a0e4

The desktop module (`:desktop`) currently reuses `app/src/main` via the `syncReusedAppSources`
Sync task, with per-file exclusions, a generated `R`/`DshRes` resource layer from Android res
(935 strings, fonts, mascot) and platform shims.

## Steps

1. Give `:sharedUi` a desktop path: either add a `jvm("desktop")` target (needs desktop
   implementations of its expect/interface surface) or consume only `commonMain` sources.
2. Point `:desktop` at `sharedUi/commonMain` + the remaining `app` sources (two Sync roots,
   disjoint packages, exclusion lists updated).
3. Resource layer decision (owner must choose):
   - A: keep the generated `R`/`DshRes` layer from `app`'s Android res (lower risk, but `:app`
     keeps its own copy while sharedUi moves to Compose Resources — two systems coexist).
   - B: switch the desktop port to sharedUi's Compose Resources (cleaner, deletes the generator,
     but the resource access layer / font loading has to be redone).
4. Recompile `:desktop:compileKotlin`, fix references, run `:desktop:renderSmoke`.
5. Package only after the above is green (not part of this branch's first pass).

## Decision (owner, 2026-11-08)

- Resource layer: **B — switch the desktop port to sharedUi's Compose Resources** and delete the
  generated R/DshRes layer from `app`'s Android res. One resource system on both sides.

## Inventory (what actually moved, measured on desktop-0.20)

- composeMultiplatform in the catalog is **1.7.1** (the desktop module pins 1.7.3 explicitly —
  align the desktop module to 1.7.1 before the build can resolve one Compose version).
- `sharedUi/src/commonMain/kotlin` packages: `connection`, `termux`, `ui.components`,
  `ui.screens.connect`, `ui.screens.pair`, `ui.theme` (69 files).
- `expect` surface the desktop side must provide (desktopMain actuals): `localizedCount`,
  `PlatformBackHandler`, `createUiFontFamily`, `createCodeFontFamily`, `createPlatformTextStyle`.
  (Our existing shims cover fonts/back handler; they become `actual` implementations.)
- `androidMain` actuals: 3 files.
- Compose Resources so far: fonts (geist family, 7), mascot drawable — strings still live in
  `app/src/main/res` (186 files there), so step 3B is a partial switch now, not a full deletion.
- The desktop module's Sync/exclusion lists and shims overlap the moved packages; the plan is to
  add a second Sync root for `sharedUi/src/commonMain/kotlin` (same package names) and remove the
  old copies of the moved files from the app sync via the exclusion list.

## Baseline (first compile after version alignment)

- `desktop/build.gradle.kts` now takes compose/kotlin-compose plugins from the version catalog
  (1.7.1) instead of pinning 1.7.3, so root aliases and this module agree.
- `:desktop:compileKotlin` fails as expected: classes that moved to `:sharedUi/commonMain`
  (`HostConfig`, `ProbeTimeouts`, `ProbeOutcome`, `ConnectMode`, `harnessBaseUrl`, … from the
  `connection` package; the `ui.theme`/`ui.components` sets; `ui.screens.connect`/`pair`) are
  unresolved because the module still only syncs `app/src/main`.
- Next concrete step: add a second Sync root for `sharedUi/src/commonMain/kotlin` into
  `desktop/build/reused-sharedui-sources` and register it in `kotlin.sourceSets`, then remove the
  now-duplicated moved files from the app sync (they are no longer in `app/`, so the exclusion
  list changes; some shims we wrote for `ui/**` may now be dead and can be deleted).

## Status — done

- `:desktop:compileKotlin` green and `:desktop:renderSmoke` green (headless PNG 64911 bytes) on the
  adapted tree.
- packaged as `0.20.0-Alpha-Build20261110-0115`:
  - Windows: `DSH-Connect-Setup-0.20.0-Alpha-Build20261110-0115.exe`
  - Linux: `DSH-Connect-0.20.0-Alpha-Build20261110-0115-amd64.deb`,
    `DSH-Connect-0.20.0-Alpha-Build20261110-0115-x86_64.AppImage`
- build commands now need `-Pdsh.iosOnly=true` (skips configuring the Android app/library targets,
  which is what lets the desktop module resolve `:sharedUi` without an Android SDK on the machine).
- Remaining follow-up (not blocking): `:app`/`:sharedUi` Android targets keep their own resources;
  the desktop port still reads strings from `app/src/main/res` until the rest of the UI moves to
  `:sharedUi`.
- Next: align Compose to 1.7.1 → add sharedUi commonMain Sync root + desktopMain actuals →
  compile and work the error list → renderSmoke.
