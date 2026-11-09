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

## Status

- Branch `desktop-0.20` created from `main` (`85c1d6f`); adaptation not started yet.
- Next: step 1 (sharedUi desktop path) → step 2 (two Sync roots) → step 3B (Compose Resources)
  → step 4 (compile + renderSmoke).
