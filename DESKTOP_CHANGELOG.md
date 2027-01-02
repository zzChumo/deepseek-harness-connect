# DSH Connect Changelog

All notable downstream desktop changes to DSH Connect are documented here.
Generated automatically from Conventional Commits (upstream Android/iOS history remains in `CHANGELOG.md`).

## [0.27.4-Release] - 2027-01-02

### Bug Fixes

- **desktop,ui**: Eliminate body cursor flicker and align interactive hand cursors ([`cba252b1`](https://github.com/zzChumo/deepseek-harness-connect/commit/cba252b16b35cdae59dee2aa1d7bc35dd7d63697))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`fbc21bed`](https://github.com/zzChumo/deepseek-harness-connect/commit/fbc21bed4ce2a55b947c4a7552988776537bb628))

## [0.27.4-Pre_Release] - 2026-12-31

### Features

- **desktop,ui**: Switch Linux sidebar resize cursor by direction with 2px deadzone ([`a9644a3c`](https://github.com/zzChumo/deepseek-harness-connect/commit/a9644a3c6515d63d82a7560ac20fb171b2e81d4b))
- **desktop,update**: Implement background new-version update notifications ([`8e7f67a5`](https://github.com/zzChumo/deepseek-harness-connect/commit/8e7f67a514317df061d7046d423e0599247cc39f))
- **desktop,notify**: Jump to target session when clicking notifications ([`db8420b7`](https://github.com/zzChumo/deepseek-harness-connect/commit/db8420b79de0e4ab6fa9eb96ede4b088e46a4bc6))

### Bug Fixes

- **ui**: Keep QueueDock and request docks above lifted multi-line composer ([`47721ea8`](https://github.com/zzChumo/deepseek-harness-connect/commit/47721ea81c97be2c8096dc0891398e3d2082af0c))
- **ui**: Balance StatsFooter bottom padding on desktop ([`dd67bb7d`](https://github.com/zzChumo/deepseek-harness-connect/commit/dd67bb7d2db3268e871e93e2931fd3c23bccaf55))
- **desktop**: Track OS light/dark theme changes live across Windows and Linux ([`0682bbab`](https://github.com/zzChumo/deepseek-harness-connect/commit/0682bbab6649187b0cb7e6b0af5e937876e5892b))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`5a0745f2`](https://github.com/zzChumo/deepseek-harness-connect/commit/5a0745f247cf1426fd22ef5cff4aecf7a10021e6))

## [0.27.3-Release] - 2026-12-30

### Features

- **ui**: Highlight unread completed background sessions in session list ([`c73ab24a`](https://github.com/zzChumo/deepseek-harness-connect/commit/c73ab24a84ffa1c1460e233e5f74994a5e5ff25e))
- **packaging**: Terminate running DSH Connect instances before installing ([`cf9ef377`](https://github.com/zzChumo/deepseek-harness-connect/commit/cf9ef377c7088e0358a5a2e353f8c92bda75711f))

### Bug Fixes

- **desktop,ui**: Prevent mouse drag text selection truncation across markdown, gaps, and streaming ([`b5645861`](https://github.com/zzChumo/deepseek-harness-connect/commit/b5645861d4b64d451e89ae9c8c54475943ebccc5))
- **desktop,notify**: Fix GNOME short-lived notification drop, sync running state, and add test alert ([`e15dcd63`](https://github.com/zzChumo/deepseek-harness-connect/commit/e15dcd6304f5bd9a2f3415c7ef378b4a4b09c50a))

### Testing

- **desktop**: Avoid StateFlow conflation in DesktopNotificationObserverTest reconnect check ([`33932291`](https://github.com/zzChumo/deepseek-harness-connect/commit/33932291f4f4c7b3bc7a1a1256f70b579ed9166a))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`07940215`](https://github.com/zzChumo/deepseek-harness-connect/commit/07940215d76c88ecc3c438663eaa5b4bee8709cc))

## [0.27.3-Pre_Release] - 2026-12-30

### Bug Fixes

- **desktop**: Add gdbus Linux notification fallback and deduplicate racing idle/turn alerts ([`08284516`](https://github.com/zzChumo/deepseek-harness-connect/commit/082845161199721f181f5aeab2cee1866a654137))

### Testing

- **sharedUi,desktop**: Fix coroutine teardown and settings race flakiness in CI ([`60f81728`](https://github.com/zzChumo/deepseek-harness-connect/commit/60f81728291bc5c83692793da3fdd2a2a3dc827c))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`dad9144a`](https://github.com/zzChumo/deepseek-harness-connect/commit/dad9144a1be067c06acb08f8af06e468d737ab0d))

## [0.27.3-Beta-1] - 2026-12-29

### Features

- **desktop**: Enable native desktop notifications and wire SessionStore notificationSink ([`e99a6196`](https://github.com/zzChumo/deepseek-harness-connect/commit/e99a619600cc720f92839cdec0a963079fe6e520))

### Bug Fixes

- **i18n**: Replace Android wording with platform-neutral system/device copy ([`97b2e0c3`](https://github.com/zzChumo/deepseek-harness-connect/commit/97b2e0c3d7dcae5d2236b95d1c12691d88801abf))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`86fa7272`](https://github.com/zzChumo/deepseek-harness-connect/commit/86fa7272ac860672d5ec871e53fe6b962652622b))

## [0.27.3-Beta] - 2026-12-29

### Bug Fixes

- **ui**: Extend card option row hover and hit area across horizontal margins ([`51a62f30`](https://github.com/zzChumo/deepseek-harness-connect/commit/51a62f30bd7eb9f49d9b68b4e38960a64ab2b6be))
- **desktop**: Prevent miss-crossed selection crash in MultiSelectionLayout ([`2e00128f`](https://github.com/zzChumo/deepseek-harness-connect/commit/2e00128fc917745e58f8767e1e805c3bd99ef92e))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`5719fe76`](https://github.com/zzChumo/deepseek-harness-connect/commit/5719fe76550b49e8063b3b8fde79b0ff0a432150))

## [0.27.3-Alpha] - 2026-12-29

### Bug Fixes

- **ui,desktop**: Narrow sidebar resize handle to 10dp and disable pane body drag ([`ef08618b`](https://github.com/zzChumo/deepseek-harness-connect/commit/ef08618b8a6d31476a78e36ec3d1057c5d0408a1))
- **session**: Emit updated session rows before rebuilding conversation on follow snapshot ([`0f1d4541`](https://github.com/zzChumo/deepseek-harness-connect/commit/0f1d4541deea44a628c252fa40743f6f1d311116))

### Refactoring

- **BREAKING** **ui**: Unify remote/settings UI, deduplicate strings, and add plugin shortcut ([`6381ff4e`](https://github.com/zzChumo/deepseek-harness-connect/commit/6381ff4eae9c28e0482fd33410558aaaed6c513f))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`f094114c`](https://github.com/zzChumo/deepseek-harness-connect/commit/f094114cfcefb88e420111183ac460c54ad9e265))

## [0.27.2-Release-Fix] - 2026-12-28

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`1e4b86cb`](https://github.com/zzChumo/deepseek-harness-connect/commit/1e4b86cb5a0dbca5699fd0eed39f925d26d5f121))

## [0.27.2-Fix-Alpha] - 2026-12-28

### Bug Fixes

- **desktop**: Prevent bidi isolate crash in CharHelpers_jvmKt and deduplicate crash dialog ([`6c583a70`](https://github.com/zzChumo/deepseek-harness-connect/commit/6c583a70453f2fd1c04fc12183556d9ce1d712a3))

### Refactoring

- **desktop**: Deduplicate X11, HiDPI, resize, download, and browser helpers ([`18723ba1`](https://github.com/zzChumo/deepseek-harness-connect/commit/18723ba1eb9c818343b92ca796ddd56dd34e1dbb))

### Testing

- **session**: Wait for generation 1 baseline and event subscriber before reconnecting ([`412685a3`](https://github.com/zzChumo/deepseek-harness-connect/commit/412685a3ec3238c1ba2ff561d5b6ca5850a5024a))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`cfc8fc36`](https://github.com/zzChumo/deepseek-harness-connect/commit/cfc8fc36359f85fc6fe7d1341b9c8c7ac676dcf1))

## [0.27.2-Release] - 2026-12-27

### Bug Fixes

- **session**: Reconcile stale running state on follow snapshot and list refresh ([`0f1c1aae`](https://github.com/zzChumo/deepseek-harness-connect/commit/0f1c1aae3d5cd79d15c8e0ff28574bb0d9f8b9b8))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`b8de32e5`](https://github.com/zzChumo/deepseek-harness-connect/commit/b8de32e5f84f58feede3d0557d5254d08be93b2c))

## [0.27.2-Pre_Release] - 2026-12-27

### Testing

- **desktop**: Run ImageComposeScene tests on Swing EDT ([`fd5401fa`](https://github.com/zzChumo/deepseek-harness-connect/commit/fd5401fa83808a29b4bd58d13196d3ec10936cbf))

### CI & Packaging

- **desktop**: Upgrade workflow actions and include sharedUi desktop tests ([`76740855`](https://github.com/zzChumo/deepseek-harness-connect/commit/7674085520a82e153dbbfa8f8568308fb0ee400f))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`9de63fd3`](https://github.com/zzChumo/deepseek-harness-connect/commit/9de63fd3854a2a7df37d16a53552eb03d9f0654e))

## [0.27.1-Release] - 2026-12-27

### Bug Fixes

- **ui**: Show file-only messages in transcript, history, and queue ([`bdc27e2a`](https://github.com/zzChumo/deepseek-harness-connect/commit/bdc27e2a80fa356de388b8332b654f4a1d7eedd9))

### Performance

- **ui**: Avoid idle infinite animations in MascotMark ([`ee2724f7`](https://github.com/zzChumo/deepseek-harness-connect/commit/ee2724f7d48e0a3b752142e1edf3e44a931ed559))
- **ui**: Throttle subagent transcript updates and virtualize subagent sheet ([`b33dd368`](https://github.com/zzChumo/deepseek-harness-connect/commit/b33dd368ece64d0481716646217aa36bf250d791))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`4e67bd46`](https://github.com/zzChumo/deepseek-harness-connect/commit/4e67bd46621dd3c65c06ce964c900d7dd5202955))

## [0.27.0-Release] - 2026-12-26

### Features

- **ui**: Add hide remote bar toggle to remote control sheet ([`b60b74b9`](https://github.com/zzChumo/deepseek-harness-connect/commit/b60b74b910e556875bd0e2c3b1a74fe6ea9e508e))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`5a5e3305`](https://github.com/zzChumo/deepseek-harness-connect/commit/5a5e3305ca2eb2125d753128b74775a15d344c8e))

## [0.27.0-Pre_Release] - 2026-12-26

### Features

- **ui**: Add setting to hide sidebar remote bar ([`286aefbd`](https://github.com/zzChumo/deepseek-harness-connect/commit/286aefbd720809747a46cea05a6776f3cfde36b6))

### Bug Fixes

- **ui,desktop**: Clamp desktop sidebar drag to 275dp minimum without collapsing ([`0fb67c74`](https://github.com/zzChumo/deepseek-harness-connect/commit/0fb67c74d34cb373e25d0e4cdb030cc0efe48614))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`c7c64fe2`](https://github.com/zzChumo/deepseek-harness-connect/commit/c7c64fe29cb0a46c5c2b64ee2f65aad55bca8320))

## [0.27.0-Alpha] - 2026-12-26

### Bug Fixes

- **subagents**: Collapse expanded subagent card when tapped again ([`3b27cd49`](https://github.com/zzChumo/deepseek-harness-connect/commit/3b27cd49717f0abdceaebf6b2bcd493867496253))

### CI & Packaging

- Commit the regenerated changelog straight to dev instead of opening a PR ([`fe59417a`](https://github.com/zzChumo/deepseek-harness-connect/commit/fe59417a48699c00bd2afac265270f4ec2b68cbe))

### Documentation

- Describe the project as a desktop port and add Windows, Linux and Gradle badges ([`9ef9c5ba`](https://github.com/zzChumo/deepseek-harness-connect/commit/9ef9c5ba42081a23e7b197e6ba3ed4e60eab2a44))
- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`897e4c64`](https://github.com/zzChumo/deepseek-harness-connect/commit/897e4c64aebe25898690e61781d0069aa79374f4))
- **changelog**: Note subagent collapse fix under Unreleased ([`72bd14aa`](https://github.com/zzChumo/deepseek-harness-connect/commit/72bd14aa5041a8a499eebb01995faff087bf1474))

## [0.26.1-Alpha] - 2026-12-24

### Features

- **ui,desktop**: Set desktop sidebar min width to 275dp and ew-resize cursor ([`b57b82dd`](https://github.com/zzChumo/deepseek-harness-connect/commit/b57b82dd27f55aa4a071b183b3428d58edcc0262))

### Bug Fixes

- **ui**: Vertically align inline action rows and unify compact action typography ([`ad65574d`](https://github.com/zzChumo/deepseek-harness-connect/commit/ad65574da7b0f0b49c36d6d24a0370fb5136629a))
- **ui**: Disable transcript item fade-out and clip LazyColumn bounds ([`fe34537b`](https://github.com/zzChumo/deepseek-harness-connect/commit/fe34537b0799552d8741752d0f34934899779add))
- **subagents**: Collapse expanded subagent card when tapped again ([`f0462f90`](https://github.com/zzChumo/deepseek-harness-connect/commit/f0462f90cc673b6e791c292ed8a933582ed743d9))

### Refactoring

- **desktop**: Simplify chrome, touch, focus, speech, and runtime control flow ([`c85b4944`](https://github.com/zzChumo/deepseek-harness-connect/commit/c85b49448e55d0cdccab53a5655a52d43323d51a))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`c03498d2`](https://github.com/zzChumo/deepseek-harness-connect/commit/c03498d2af8d0c6e8465b2fcdb456c2ba755bf79))

## [0.26.0-Release] - 2026-12-18

### Features

- **desktop**: Enable GitHub release update check against downstream repo ([`b445f137`](https://github.com/zzChumo/deepseek-harness-connect/commit/b445f137ae8c7aa2030a9dc5e67c95cf2313326f))

## [0.26.0-Alpha] - 2026-12-18

### Features

- **theme**: Add optional festive composer themes with Settings toggle ([`1ce2ee3a`](https://github.com/zzChumo/deepseek-harness-connect/commit/1ce2ee3ac01c87a17d200a64ee13aea27a857ddc))

### Bug Fixes

- **desktop**: Lower minimum window width on Windows to 720 ([`02d71121`](https://github.com/zzChumo/deepseek-harness-connect/commit/02d7112117e49d01936359d956da91241ffadc42))
- **preview**: Pass resolvedPath on directory handoff and avoid double-prefixing ([`2e4408bb`](https://github.com/zzChumo/deepseek-harness-connect/commit/2e4408bbd2ab49fd847f61d001c32d0fab77b915))
- **preview**: Resolve a relative link against the session's working directory ([`b77e50c3`](https://github.com/zzChumo/deepseek-harness-connect/commit/b77e50c39c058a6d646ffc36d22b49feeececd2b))
- **desktop**: Enable terminal text selection with Ctrl+Shift+C/V shortcuts ([`c7e11c5a`](https://github.com/zzChumo/deepseek-harness-connect/commit/c7e11c5aeefb7f2cc6010fbb423c42a1e3f6b34a))

### Testing

- **preview**: Cover the working-directory retry and wire the new seam ([`79f2a157`](https://github.com/zzChumo/deepseek-harness-connect/commit/79f2a157f9407ddc62a7e63ab56a3b83a3eb4fcb))

### Documentation

- **changelog**: Note the working-directory fix under Unreleased ([`15a05452`](https://github.com/zzChumo/deepseek-harness-connect/commit/15a054525c1498bd732c8c21e7fd0109a5a60f3e))
- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`1d08025b`](https://github.com/zzChumo/deepseek-harness-connect/commit/1d08025bf366603f9abb841fca0e9735b4f01fbb))

## [0.25.3-Release] - 2026-12-13

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`59862024`](https://github.com/zzChumo/deepseek-harness-connect/commit/5986202476fcd8c02aca1096e81d9f083b889628))

## [0.25.3-Pre_Release] - 2026-12-13

### Bug Fixes

- **packaging**: Sanitize underscores in Debian control Version field ([`40321213`](https://github.com/zzChumo/deepseek-harness-connect/commit/403212139da147fb92f46d47ad2867472634ea94))
- **ui**: Stop SideScrollWheelHost from hijacking plain vertical wheel over code blocks ([`1c935e8f`](https://github.com/zzChumo/deepseek-harness-connect/commit/1c935e8f01e2b4f19acc2158cef2b1b993262a7d))
- **desktop**: Decouple Linux XToolkit bridge from java.awt peer reflection to restore XIM caret tracking ([`72c89a9f`](https://github.com/zzChumo/deepseek-harness-connect/commit/72c89a9f59241e44b69f6d47191bdd6ff5918cfb))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`d84029b9`](https://github.com/zzChumo/deepseek-harness-connect/commit/d84029b92ec04e3956dc164b5518f71940cd1503))

## [0.25.3-Alpha-2-touch-fix-2] - 2026-12-13

### Bug Fixes

- **ui**: Disable inline SelectionContainer on touch inside holdable UserBubble ([`40649d4b`](https://github.com/zzChumo/deepseek-harness-connect/commit/40649d4bd7b95db36b7c9761f6f6d52e061cd810))

## [0.25.3-Alpha-2-touch-fix-1] - 2026-12-13

### Bug Fixes

- **desktop**: Subscribe XInput2 touch events on leaf SkiaLayer XID ([`7738d188`](https://github.com/zzChumo/deepseek-harness-connect/commit/7738d1886866599899a66d106eac310665df0593))

## [0.25.3-Alpha-2-touch-fix] - 2026-12-13

### Features

- **desktop**: Add native Windows WM_POINTER and Linux XInput2 touch bridge ([`d6186a01`](https://github.com/zzChumo/deepseek-harness-connect/commit/d6186a01f853136c5aafd5a67f20b551036bd365))

### Bug Fixes

- **desktop**: Bridge Linux X11 button 6/7 and Windows WM_MOUSEHWHEEL to horizontal scroll ([`7384e6bf`](https://github.com/zzChumo/deepseek-harness-connect/commit/7384e6bf5f18c6e00681d1b82fd178af5160cced))

## [0.25.3-Alpha-2] - 2026-12-13

### Bug Fixes

- **ui,desktop**: Intercept wheel events above vertical scroll hosts for SideScroll ([`026e10c4`](https://github.com/zzChumo/deepseek-harness-connect/commit/026e10c4198bb90aae1a7f5d9394d6a0d6ec18ad))
- **desktop**: Stamp the app version from DSH_VERSION_NAME ([`25e7f496`](https://github.com/zzChumo/deepseek-harness-connect/commit/25e7f49674ff9c575fbac3088a4cc60f9a1a903f))
- **desktop**: Harden log writer against trailing NULs and add rotation ([`b2832f12`](https://github.com/zzChumo/deepseek-harness-connect/commit/b2832f122406812a44458e075c80be0ca9f60a8a))
- **desktop**: Paint terminal cursor on trailing spaces and remove temporary diagnostics ([`d29425e0`](https://github.com/zzChumo/deepseek-harness-connect/commit/d29425e0ca4c3f4ae0ed96f71be0cda860441fac))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`f07d1ff3`](https://github.com/zzChumo/deepseek-harness-connect/commit/f07d1ff30d20b315142d7473b0f59008f3b072c4))

### Miscellaneous

- Ignore the packaging build environment at the repository root ([`bd0fbd1a`](https://github.com/zzChumo/deepseek-harness-connect/commit/bd0fbd1adbf13d3bd44977a4af7bfd837d264c83))

## [0.25.3-Alpha] - 2026-12-12

### Features

- **sharedUi**: Walk the composer's message history with Up and Down ([`63dff99f`](https://github.com/zzChumo/deepseek-harness-connect/commit/63dff99f496892ca54a5003d9f71cdd67cca2bba))
- **site**: Retarget the landing page to 0.25.2-Release ([`8583a548`](https://github.com/zzChumo/deepseek-harness-connect/commit/8583a548ee6014a88a8886b76cc3f40f20f93610))
- **site**: Add a GAF-based landing page sample for the latest pre-release ([`5c7d4065`](https://github.com/zzChumo/deepseek-harness-connect/commit/5c7d4065960c75221dfb5dbfdcd17a10acad590b))

### Bug Fixes

- **ui,desktop**: Forward unconsumed top wheel pull-to-refresh, harden right-click, and log diagnostics ([`ff71a0b2`](https://github.com/zzChumo/deepseek-harness-connect/commit/ff71a0b24d41f81b995eb10dc53a4b249c72c186))

### Documentation

- **readme**: Take the centred logo from main ([`39a1d0ce`](https://github.com/zzChumo/deepseek-harness-connect/commit/39a1d0ce8ff7fab9fa66dc91e067e6457d027287))
- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`5d9abb3f`](https://github.com/zzChumo/deepseek-harness-connect/commit/5d9abb3f5a4c71fa88cb6ed2055fe10879a57b90))

### Miscellaneous

- **desktop**: Add terminal cursor state diagnostic logging ([`8d3a84c0`](https://github.com/zzChumo/deepseek-harness-connect/commit/8d3a84c0e355a64b818a3e2620d7dbc951ae9be2))
- **site**: Move the landing page to the pages branch ([`00d2dfc6`](https://github.com/zzChumo/deepseek-harness-connect/commit/00d2dfc66e3d7216d63847d96a5a3b9e069b26a8))

## [0.25.2-Release] - 2026-12-10

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md ([`510e99df`](https://github.com/zzChumo/deepseek-harness-connect/commit/510e99df2a376e5f6351d3c82f35ebf5e2a8822e))

## [0.25.2-Pre_Release] - 2026-12-09

### Bug Fixes

- **desktop**: Keep caption buttons clear of the rounded Windows 11 window corner ([`864cf3c8`](https://github.com/zzChumo/deepseek-harness-connect/commit/864cf3c8748f93f9d318e60a2466d3b827d5f184))
- **ui**: Prevent collectLatest from cancelling partial pull-to-refresh retraction ([`b502a243`](https://github.com/zzChumo/deepseek-harness-connect/commit/b502a243241ec8c35fb1f54c9775df5112141a7e))
- **desktop**: Apply signal probe and search budget to AudioSystem default fallback ([`81f44a03`](https://github.com/zzChumo/deepseek-harness-connect/commit/81f44a03f0c76a15e3dcb020135c3a2539a9dcc8))
- **desktop**: Probe capture candidates and skip digital-silence lines ([`853c14df`](https://github.com/zzChumo/deepseek-harness-connect/commit/853c14df5fb33bcae1aef88fa19ddaec908db45b))

### CI & Packaging

- **changelog**: Raise the regenerated changelog as a pull request ([`287edd0a`](https://github.com/zzChumo/deepseek-harness-connect/commit/287edd0a06c32b697b781f89fed28ccd5f26647e))
- **changelog**: Build the full changelog with the in-repo generator ([`71cb068d`](https://github.com/zzChumo/deepseek-harness-connect/commit/71cb068d12b3061c081405b8de3de3cf5aa28672))

### Documentation

- **changelog**: Regenerate DESKTOP_CHANGELOG.md through 0.25.2-Beta ([`7a7f7a56`](https://github.com/zzChumo/deepseek-harness-connect/commit/7a7f7a56e216b2d2af2b6bf628cc8a1302a933cc))

### Miscellaneous

- Ignore the upstream Android/iOS workflows so an upstream merge cannot restore them ([`ff77bd4f`](https://github.com/zzChumo/deepseek-harness-connect/commit/ff77bd4f65e1c1b72750a26a6349cf4a0862e047))

## [0.25.2-Beta] - 2026-12-09

### Bug Fixes

- **desktop**: Fall back to session effectiveWorkingDirectory for relative preview paths ([`2fa1e651`](https://github.com/zzChumo/deepseek-harness-connect/commit/2fa1e651bd5d30c89ea41bb68b15b3f8a349e7f9))
- **desktop**: Unblock text selection and copy in Markdown file preview ([`157c5202`](https://github.com/zzChumo/deepseek-harness-connect/commit/157c5202b0308e76aceaa430f3487f0a58afa5ce))
- **desktop**: Restore AWT SkiaLayer and composer focus after image/file picker dialog ([`2dba529a`](https://github.com/zzChumo/deepseek-harness-connect/commit/2dba529a7f90204a9322767e7152d4beea99c91a))
- **ui**: Synthesize nested-scroll pre-fling settle so desktop pull-to-refresh triggers refresh ([`5bf8d406`](https://github.com/zzChumo/deepseek-harness-connect/commit/5bf8d4063f2ae694ce1f0650b6d7fcbeb6ecd2f8))

### Performance

- **desktop**: Optimize terminal buffer/rendering, animated previews, speech DSP, and Linux XIM sync ([`5f4767fe`](https://github.com/zzChumo/deepseek-harness-connect/commit/5f4767fe8e1135d7065a757d5919d31de9d5142f))
- **desktop,packaging**: Optimize image caching/downsampling, Win32 chrome polling, and JVM GC flags ([`0f725537`](https://github.com/zzChumo/deepseek-harness-connect/commit/0f725537986389916b17b1409e4e99bac59ff005))

### Refactoring

- **desktop**: P2b split shell, terminal emulator, and browser modules with LazyColumn and scrollback caching ([`4ae30993`](https://github.com/zzChumo/deepseek-harness-connect/commit/4ae309937fb4076cc3331f272deb168be39c64c2))
- **desktop**: P2a split voice engine and local harness runtime into cohesive modules ([`16faca52`](https://github.com/zzChumo/deepseek-harness-connect/commit/16faca529768f6b63119d513a0b37dee7408b30e))
- **desktop,packaging**: P1 extract shared X11/DWM/process helpers and deduplicate Linux launcher ([`c24b469c`](https://github.com/zzChumo/deepseek-harness-connect/commit/c24b469c5cdb6965335abd7a1b011112f61c30b6))
- **desktop**: P0 cleanup — fix bugs, thread-safety, leaks, and remove dead shims ([`96f1c7ec`](https://github.com/zzChumo/deepseek-harness-connect/commit/96f1c7ec07fdda87fb98d18c97d8b39472c05c61))

### Testing

- **desktop**: P3 add 35 headless JVM unit tests for voice, HiDPI, runtime, VT100, browser, and prefs ([`a40bfa59`](https://github.com/zzChumo/deepseek-harness-connect/commit/a40bfa59ad9d6e24618e9eb62255f103ba3b2a39))

### CI & Packaging

- **changelog**: Add automated Conventional Commits changelog generator and workflow ([`c6f49c20`](https://github.com/zzChumo/deepseek-harness-connect/commit/c6f49c20935fd908701a5616e21595f7f54aa2bd))
- Remove upstream Android/iOS workflow configs ([`d1a72859`](https://github.com/zzChumo/deepseek-harness-connect/commit/d1a728595f7ef1906fd0cae8a708a7f775e71d3e))
- **desktop**: Add GitHub Actions desktop verify workflow ([`827509bb`](https://github.com/zzChumo/deepseek-harness-connect/commit/827509bb2cf807fc78f7a946237bcc11f8a9b479))

### Documentation

- Document GitHub Actions CI workflows in AGENTS.md ([`f3e28b8a`](https://github.com/zzChumo/deepseek-harness-connect/commit/f3e28b8a32a4387637fcef2bba3e395759a6451d))
- Require English Conventional Commits in AGENTS.md ([`37f1e134`](https://github.com/zzChumo/deepseek-harness-connect/commit/37f1e1341a0a80f52bdfee43f6004aa496834336))

### Miscellaneous

- Bump version to 0.25.2-Beta ([`b12334f0`](https://github.com/zzChumo/deepseek-harness-connect/commit/b12334f09c484ed7eddf9b42f91c7edc8bed575d))
- Untrack and ignore local AGENTS.md ([`82722281`](https://github.com/zzChumo/deepseek-harness-connect/commit/827222817035ddd151c929e7f0bf800154375e04))

## [0.25.2-Alpha] - 2026-12-07

### Bug Fixes

- **ui,desktop**: Unblock text selection in assistant/user messages and fix Linux GNOME/Wayland un-maximize and edge resize ([`07801786`](https://github.com/zzChumo/deepseek-harness-connect/commit/0780178645f5736ae20729556a38fa65d9418938))
- **desktop**: Fix terminal focus retention on click/open and restore CJK language pinning in Sherpa-ONNX ([`63152909`](https://github.com/zzChumo/deepseek-harness-connect/commit/63152909530dd12f209331647dd282611122b1f5))

### Miscellaneous

- Ignore local root RELEASE_NOTES.md ([`47741557`](https://github.com/zzChumo/deepseek-harness-connect/commit/477415573fe6371b977473b16c3ec89c1551ea8d))

## [0.25.1-Release] - 2026-12-07

### Bug Fixes

- **desktop**: Improve Sherpa-ONNX capture DSP (48kHz, sinc decimation, 85Hz HPF, RMS limiter, auto lang) ([`6d3805f3`](https://github.com/zzChumo/deepseek-harness-connect/commit/6d3805f388498c86a685873f78566bc69a9ad878))

## [0.25.1-Pre_Release-1] - 2026-12-07

### Features

- **desktop**: Unify Linux built-in harness onto rootless local Node runtime ([`0a7c0d20`](https://github.com/zzChumo/deepseek-harness-connect/commit/0a7c0d203e134ad220bb90c9af3b988be98c4ad8))

### Bug Fixes

- **desktop**: Harden Sherpa-ONNX tail drain, anti-aliasing, JSON parsing, and WAV cleanup ([`3ec132c8`](https://github.com/zzChumo/deepseek-harness-connect/commit/3ec132c8fa68b1f9cac98e986095ef261aa1bc59))
- **desktop**: Sync XIM XNSpotLocation for Linux IBus/Fcitx candidate positioning ([`09dc1cb0`](https://github.com/zzChumo/deepseek-harness-connect/commit/09dc1cb082d0a6c4823fb4f61e7b9649bfe4b3f7))
- **desktop**: Use GNOME/Wayland display scale APIs and avoid OpenJDK X11 fractional truncation ([`bf1fe276`](https://github.com/zzChumo/deepseek-harness-connect/commit/bf1fe276bed1c744ff529d554cfbc963f365df78))
- **desktop**: Harden Sherpa-ONNX dictation capture, process I/O, and Windows DLL wiring ([`0b3f3c12`](https://github.com/zzChumo/deepseek-harness-connect/commit/0b3f3c1217498162dee149e14251fe92b769d386))

## [0.25.1-Pre_Release] - 2026-12-07

### Features

- **desktop**: Reuse upstream adaptive shell and docked sidebar layout ([`42100f69`](https://github.com/zzChumo/deepseek-harness-connect/commit/42100f695c40c4288a8214ff6c2e0b8ca77799cd))
- **desktop**: Implement native workspace terminal emulator and full browser tab ([`c1c014ba`](https://github.com/zzChumo/deepseek-harness-connect/commit/c1c014ba77f2ff21815d13e7f87c11bbc0217d69))

### Bug Fixes

- **desktop,core,sharedUi**: Resolve audit issues C1, C3, C4, H1-H24 ([`89d7d297`](https://github.com/zzChumo/deepseek-harness-connect/commit/89d7d297eaaaca75675fffb120173120ff4be820))

### CI & Packaging

- **packaging**: Make NSIS compressor configurable and default to zlib ([`4aff7c5b`](https://github.com/zzChumo/deepseek-harness-connect/commit/4aff7c5bbbf423b5da72a4cf8424b00a798146e0))

### Miscellaneous

- Remove stray temp file and leftover desktop debug probes ([`adc9ce89`](https://github.com/zzChumo/deepseek-harness-connect/commit/adc9ce897e48307dda963cf7a0af5011af892d7e))
- Ignore system caches, editor directories, and debug files ([`d365539d`](https://github.com/zzChumo/deepseek-harness-connect/commit/d365539d966f8c0c4bf76ca7d099ea609907065b))

## [0.25.1-Alpha] - 2026-12-04

### Bug Fixes

- **desktop**: Resolve microphone capture phase cancellation, silence gating, and language pinning in Sherpa speech engine ([`f055afc6`](https://github.com/zzChumo/deepseek-harness-connect/commit/f055afc6968f6df1045de67a7dfb208b657fdad1))
- **ui**: Enable cursor text selection across markdown and user messages ([`79403b55`](https://github.com/zzChumo/deepseek-harness-connect/commit/79403b557d4a3ba2bc47d380600a0e0230d8a5d1))

## [0.25.0-Release] - 2026-12-03

### Features

- **desktop**: Fix dictation stop trigger and bundle sherpa-onnx offline model into packages ([`fe21b898`](https://github.com/zzChumo/deepseek-harness-connect/commit/fe21b89875b88f6b4b4116efa8597462b8feb10b))
- **desktop**: Unify voice input to Sherpa-ONNX engine with Win+H fallback ([`b2b1b0a5`](https://github.com/zzChumo/deepseek-harness-connect/commit/b2b1b0a547abbc8db5a87109dada16836539af91))

### Bug Fixes

- **desktop**: Correct Sherpa-ONNX SenseVoice invocation and audio capture ([`06d1223d`](https://github.com/zzChumo/deepseek-harness-connect/commit/06d1223d689d0cd058719d0167c73a668507e810))
- **desktop**: Ensure app.jar and icon are properly staged and launched on Windows ([`d8143574`](https://github.com/zzChumo/deepseek-harness-connect/commit/d81435746eca1058f78fbd6176c006a47216f620))

### CI & Packaging

- **linux**: Show "DSH Connect" as the .desktop entry name ([`5bff9cd4`](https://github.com/zzChumo/deepseek-harness-connect/commit/5bff9cd4bbabfa6322d168708aeae7a620913da4))

### Documentation

- AGENTS.md — a release request is the API permission ([`7e3a657c`](https://github.com/zzChumo/deepseek-harness-connect/commit/7e3a657c855b16894a2fe395bc413e23c86c9e6d))
- AGENTS.md — push code with git over HTTPS, never the GitHub API ([`e30436a2`](https://github.com/zzChumo/deepseek-harness-connect/commit/e30436a26876e32a0bcf0e4975f881cd874fb7e0))
- AGENTS.md — origin is GitHub again, GitLab becomes old-origin ([`3e15fbe4`](https://github.com/zzChumo/deepseek-harness-connect/commit/3e15fbe478e478aca738d1f26f4839130e376aa0))

## [0.25.0-Beta] - 2026-11-30

### Features

- **desktop**: Implement voice input with Windows native SAPI & Linux Sherpa-ONNX ([`6dc209e3`](https://github.com/zzChumo/deepseek-harness-connect/commit/6dc209e34489da4407867c18740a98fd85817dab))
- **desktop**: Auto-adopt a running local harness on startup ([`3f5b37e3`](https://github.com/zzChumo/deepseek-harness-connect/commit/3f5b37e3b3f559c7fd963cfecc65a2bb042686ef))

### Bug Fixes

- **desktop**: Restrict mouse hold gestures to right-click ([`a370736b`](https://github.com/zzChumo/deepseek-harness-connect/commit/a370736bfa12a0146bfed992d8c850b8335368cc))
- **desktop**: Restore full file preview and non-text renderers ([`2043556f`](https://github.com/zzChumo/deepseek-harness-connect/commit/2043556f8f5a6495372f5f0bd72b77b807b72b27))
- **desktop**: Resolve M1 and M3-M6 medium-severity bugs ([`b0718a79`](https://github.com/zzChumo/deepseek-harness-connect/commit/b0718a7980a572b957405504efb5571d72e3d9cd))
- **desktop**: Resolve H1-H4 high-severity local harness bugs ([`a9aa8b0a`](https://github.com/zzChumo/deepseek-harness-connect/commit/a9aa8b0a5d310c8b4d9b63c53c59cb5e8e7af6fd))
- **desktop**: Adoption wins over a Start that races it ([`ca73469d`](https://github.com/zzChumo/deepseek-harness-connect/commit/ca73469d2ada68de73a2e7c85d10e1c90fdff9c1))
- **desktop**: Keep the launch token out of the failure tail too ([`b391ce87`](https://github.com/zzChumo/deepseek-harness-connect/commit/b391ce8734d546c9d98697bb43363882a9594e43))
- **desktop**: Adopt the harness that is actually holding the port ([`f3d20b50`](https://github.com/zzChumo/deepseek-harness-connect/commit/f3d20b50be774e9cd57fc68d73ead52162bc4a87))
- **desktop**: Fix 3-5s UI freeze + make local harness die with the app (plan A) ([`9b1afd2b`](https://github.com/zzChumo/deepseek-harness-connect/commit/9b1afd2b907d161722096ba5b330aec092e5cdfd))
- **desktop**: Enforce Node >= 24.9.0, add npmmirror fallback, and implement clipboard image/file paste ([`9c8c0146`](https://github.com/zzChumo/deepseek-harness-connect/commit/9c8c01467588d9fbea0e188e69d3579a72868609))
- **desktop**: Provide LocalContext by default and scope DesktopProviders over entire window ([`6f4637f5`](https://github.com/zzChumo/deepseek-harness-connect/commit/6f4637f5ad5cb6572698b2220146bfffd7f1520f))
- **desktop**: Npm @latest dist-tag for @deepseek-ai/dsh & mount full-screen dialogs below title bar ([`fd03c376`](https://github.com/zzChumo/deepseek-harness-connect/commit/fd03c376a052d20cea8d4549dbf732dc67681661))
- **desktop**: Windows npm probe, chroot script as testable pure function, no self-initiated packaging ([`eb4e4cb8`](https://github.com/zzChumo/deepseek-harness-connect/commit/eb4e4cb891410c86525fd395ef965e7f321c4e03))

### Documentation

- README — pull the 'Original README' wording from main (4c6a8a9f) ([`c671d046`](https://github.com/zzChumo/deepseek-harness-connect/commit/c671d046869c762965a9f39739a9ae70bbdb9081))
- Desktop local harness deployment plan (decisions + open questions) ([`2e44ac5c`](https://github.com/zzChumo/deepseek-harness-connect/commit/2e44ac5cf466406cecf0c246f3e505c870542dac))
- README — add desktop build and packaging instructions ([`2b780ac7`](https://github.com/zzChumo/deepseek-harness-connect/commit/2b780ac787c020115ea146493cdefdca3ed7fb0d))
- README — blank line after intro, label the original README section bilingually ([`25a06069`](https://github.com/zzChumo/deepseek-harness-connect/commit/25a06069f42baec500401e08355341459d6b796d))
- English tagline under the Chinese intro in README ([`6efc4d0a`](https://github.com/zzChumo/deepseek-harness-connect/commit/6efc4d0ac021d60eb19e5833b1e90430f1d480d1))
- Record branch workflow — new work goes to dev first ([`944260e5`](https://github.com/zzChumo/deepseek-harness-connect/commit/944260e522e9eeb01374652d53f2b681fe576a8b))
- SharedUi inventory for the desktop adaptation ([`824d3b2e`](https://github.com/zzChumo/deepseek-harness-connect/commit/824d3b2e8221e5616f0b6ea71853662a1a8281d6))
- Choose sharedUi Compose Resources for the desktop port ([`544286aa`](https://github.com/zzChumo/deepseek-harness-connect/commit/544286aaa90b5bbbaa19810e9faf8594fbaa2379))
- Desktop port adaptation plan for upstream 0.20.0 ([`3dd28cf7`](https://github.com/zzChumo/deepseek-harness-connect/commit/3dd28cf77fb2d7ef50af247a6b3ceb9863672e12))
