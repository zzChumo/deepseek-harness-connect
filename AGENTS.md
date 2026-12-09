# Repository workflow (DSH Connect — downstream port)

This repository is the Windows/Linux desktop port of `sorsama/deepseek-harness-mobile`
(upstream). It is a fork, not a patch series: `main` follows the upstream release line plus
the `desktop/` and `packaging/` trees, and `dev` is where new work lands.

## Branch policy

- **All new changes go to `dev` first and are pushed to `origin` (GitHub) immediately.**
  Do not commit new work directly to `main`.
- `main` only advances by merging `dev` after the desktop build is green
  (`:desktop:compileKotlin` and `:desktop:renderSmoke`), and the result is pushed to `origin`.
- `old-origin` is the previous GitLab remote. It still holds the release history and releases
  that were published while GitLab was primary; keep it in sync when the owner asks, but do not
  treat it as the primary any more.
- `upstream` is the read-only source for `git fetch upstream`; never merge it into `dev`/`main`
  without the owner's instruction.

## Commit messages

- **All commit messages must be written in English and follow the
  [Conventional Commits](https://www.conventionalcommits.org/) specification**
  (`<type>[optional scope]: <description>`, e.g. `feat(desktop): ...`, `fix(desktop): ...`,
  `refactor(desktop): ...`, `test(desktop): ...`, `ci(desktop): ...`, `docs: ...`, `chore: ...`).

## Remotes

| name | url | role |
| --- | --- | --- |
| `origin` | https://github.com/zzChumo/deepseek-harness-connect | primary (push here) |
| `old-origin` | https://gitlab.com/gstchumo/dsh-connect | previous source (releases/history kept) |
| `upstream` | https://github.com/sorsama/deepseek-harness-mobile | upstream, read-only |

GitHub currently carries `main`, `dev`, and the release tags mirrored from GitLab
(`v0.19.2`, `v0.20.0-Alpha`, `v0.20.1`, `v0.24.0`, `v0.25.0-Beta`). Note that the downstream
`v0.24.0` tag points at the port's merge commit (`17853d4d`), not at upstream's `v0.24.0`
(`8774f92f`), because GitLab re-tagged it for the desktop release.

## Build / verify

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
export PATH=$JAVA_HOME/bin:$PATH

# desktop module (needs -Pdsh.iosOnly=true: the shared :sharedUi KMP module otherwise wants an
# Android SDK to configure its android target)
/opt/gradle-8.13/bin/gradle :desktop:compileKotlin --no-daemon --configure-on-demand \
  -Pdsh.iosOnly=true -Pkotlin.compiler.execution.strategy=in-process

/opt/gradle-8.13/bin/gradle :desktop:renderSmoke --no-daemon --configure-on-demand \
  -Pdsh.iosOnly=true -Pkotlin.compiler.execution.strategy=in-process
```

Packaging (see `packaging/README.md` and `docs/DESKTOP-020-PORT.md`):

- Windows: `:desktop:stageWindowsApp` then `packaging/build-installer.sh` (env `APP_SRC`,
  `OUT_FILE`, `PRODUCT_VERSION`, `VI_VERSION`, `LAUNCHER*`).
- Linux: `:desktop:stageLinuxApp` then `packaging/linux/build-deb.sh` and
  `packaging/linux/build-appimage.sh` (env `VERSION`, `OUT`).
- Version scheme for the current train: `0.20.0-Alpha-BuildYYYYMMDD-HHMM`; keep all build
  artifacts exclusively in `packaging/out/`. **Never copy or place build artifacts into
  `/home/dsh/shared/dsh-connect/` anymore.**

### Packaging requires explicit permission

- **Never build installers/packages on your own initiative.** Do not run
  `packaging/build-installer.sh`, `packaging/linux/build-deb.sh`, or
  `packaging/linux/build-appimage.sh` — and never copy/publish artifacts to
  `/home/dsh/shared/dsh-connect/` — unless the owner has asked for a package in this turn.
- Fixes, commits, and pushes to `dev` do **not** imply a rebuild: finish the code change, verify
  with `:desktop:compileKotlin` + `:desktop:renderSmoke`, report, and wait for an explicit
  "打包 / package" instruction (the owner usually names the version too).
- When the owner asks to wait until another platform is verified first, hold the packaging step
  for all platforms and package them together once told.

## Continuous Integration (GitHub Actions)

Upstream Android/iOS workflows (`ci.yml`, `release.yml`) have been removed; this downstream port
maintains two read-only (`permissions: contents: read`) GitHub Actions workflows:

| workflow | file | triggers | what it does |
| --- | --- | --- | --- |
| **Desktop CI** | `.github/workflows/desktop-ci.yml` | `push` / `pull_request` on `dev` and `main` (path-filtered to `desktop/**`, `packaging/**`, `core/**`, `sharedUi/**`, `app/src/main/java/**`, Gradle config, and itself), plus `workflow_dispatch` | Runs on `ubuntu-latest` (Temurin JDK 17, Gradle 8.13). Checks packaging shell scripts (`bash -n` / `sh -n`) and `packaging/generate-changelog.py` (`py_compile`), runs `:desktop:compileKotlin :desktop:test :desktop:renderSmoke` with `-Pdsh.iosOnly=true`, and uploads `/tmp/dsh-desktop-smoke.png` + test reports as artifact `desktop-ci-outputs` (7-day retention). |
| **Generate Changelog** | `.github/workflows/changelog.yml` | `push` of `v*` tags, plus `workflow_dispatch` (optional `from_ref`, `to_ref`, `title`) | Runs `orhun/git-cliff-action@v4` with `cliff.toml` (or `packaging/generate-changelog.py` for custom `workflow_dispatch` ranges), writes a preview to `$GITHUB_STEP_SUMMARY`, and uploads `DESKTOP_CHANGELOG.md` + `RELEASE_NOTES.md` as artifact `desktop-changelog` (30-day retention). |

Key CI constraints:

- **Read-only by design**: neither workflow builds installers/packages, commits back to the repo,
  pushes via the GitHub API, or publishes GitHub Releases.
- **No local trigger from packaging**: running local packaging scripts does not invoke CI; CI only
  runs on GitHub after a `git push` (to `dev`, `main`, or a `v*` tag) or manual `workflow_dispatch`.
- Keep `.github/workflows/ci.yml` and `.github/workflows/release.yml` absent when syncing downstream.

## Pushing code: git over HTTPS only, never the GitHub API

- **Code never goes up through the GitHub API.** Commits, branches and tags are published with a
  plain `git push` over HTTPS. API-driven submissions look like automation to GitHub and can get
  the account flagged, so they are not an option to reach for.
- **If a push fails for network reasons, stop and ask.** Report the failure and ask the owner
  whether that single operation may fall back to the GitHub API. Never make that call alone, and
  never switch to the API because it looks faster or more reliable.
- GitHub release metadata (a release title/body on an existing tag) has no git equivalent, so it
  is the only thing that may use the API. **Asking for a release is itself the permission**: when
  the owner says to publish a release, go ahead and use the API — do not stop to ask again.
  Publishing releases nobody asked for is still off-limits, and the tags themselves are always
  pushed with git.


## Credentials

- **GitHub (`origin`)**: the shared credential store (`/home/dsh/test/.git-credentials`, the
  global `credential.helper = store --file=...`) supplies the account `zzChumo`.
- **GitLab (`old-origin`)**: credentials live in a GPG-encrypted file
  (`~/.config/dsh/gitlab.pat.gpg`) behind `~/.local/bin/git-credential-dsh`; the repository's
  local `credential.helper` points at it and only answers for `gitlab.com`.

Never write any token in plaintext into the repo, the credentials store, logs, or chat. Both
remotes push over HTTPS; nothing here needs an SSH key.
