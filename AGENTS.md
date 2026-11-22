# Repository workflow (DSH Connect — downstream port)

This repository is the Windows/Linux desktop port of `sorsama/deepseek-harness-mobile`
(upstream). It is a fork, not a patch series: `main` follows the upstream release line plus
the `desktop/` and `packaging/` trees, and `dev` is where new work lands.

## Branch policy

- **All new changes go to `dev` first and are pushed to `origin` (GitLab) immediately.**
  Do not commit new work directly to `main`.
- `main` only advances by merging `dev` after the desktop build is green
  (`:desktop:compileKotlin` and `:desktop:renderSmoke`), and the result is pushed to `origin`.
- `old-origin` is the GitHub mirror (currently unreachable: the account is suspended). Do not
  push there without the owner asking; it is a backup, not the primary.
- `upstream` is the read-only source for `git fetch upstream`; never merge it into `dev`/`main`
  without the owner's instruction.

## Remotes

| name | url | role |
| --- | --- | --- |
| `origin` | https://gitlab.com/gstchumo/dsh-connect | primary (push here) |
| `old-origin` | https://github.com/zzChumo/deepseek-harness-connect | GitHub mirror, suspended |
| `upstream` | https://github.com/sorsama/deepseek-harness-mobile | upstream, read-only |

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


## Credentials

GitLab push credentials live in a GPG-encrypted file (`~/.config/dsh/gitlab.pat.gpg`) behind
`~/.local/bin/git-credential-dsh`; the repository's local `credential.helper` points at it.
Never write the token in plaintext into the repo, the credentials store, logs, or chat.
