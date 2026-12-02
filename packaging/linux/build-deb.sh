#!/usr/bin/env bash
# Builds an amd64 .deb from the staged Linux app image (jars only; the system JRE is a dependency).
set -euo pipefail
PKG_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REPO="$(cd "$PKG_DIR/.." && pwd)"
APP_SRC="${APP_SRC:-$REPO/desktop/build/linux/app}"
OUT="${OUT:-$PKG_DIR/out/DSH-Connect-0.19.3-hidpi2-amd64.deb}"
VERSION="${VERSION:-0.19.3+hidpi2}"
WORK="$(mktemp -d)"
ROOT="$WORK/pkg"

mkdir -p "$ROOT/DEBIAN" "$ROOT/opt/dsh-connect/lib" "$ROOT/opt/dsh-connect/bin" \
         "$ROOT/opt/dsh-connect/sherpa-onnx/models" \
         "$ROOT/usr/bin" "$ROOT/usr/share/applications" "$ROOT/usr/share/icons/hicolor/256x256/apps"
cp -a "$APP_SRC/lib/." "$ROOT/opt/dsh-connect/lib/"

if [[ -d "$PKG_DIR/cache/sherpa-onnx/linux-x64" ]]; then
  cp -a "$PKG_DIR/cache/sherpa-onnx/linux-x64/." "$ROOT/opt/dsh-connect/sherpa-onnx/"
  [[ -f "$PKG_DIR/cache/sherpa-onnx/model.int8.onnx" ]] && cp "$PKG_DIR/cache/sherpa-onnx/model.int8.onnx" "$ROOT/opt/dsh-connect/sherpa-onnx/models/"
  [[ -f "$PKG_DIR/cache/sherpa-onnx/tokens.txt" ]] && cp "$PKG_DIR/cache/sherpa-onnx/tokens.txt" "$ROOT/opt/dsh-connect/sherpa-onnx/models/"
fi

cat > "$ROOT/opt/dsh-connect/bin/dsh-connect" <<'LAUNCH'
#!/bin/sh
# Launcher for DSH Connect.
#
# Java's AWT (and therefore Compose Desktop on JDK 17) has no native Wayland backend: it needs
# X11, which on a Wayland session means XWayland. This script finds a *headful* JRE (the -headless
# packages ship no libawt_xawt.so at all) and points AWT at the XWayland display when the session
# only exports WAYLAND_DISPLAY.
DIR=/opt/dsh-connect

pick_java() {
  for candidate in "${JAVA_HOME:+$JAVA_HOME/bin/java}" /usr/bin/java /usr/lib/jvm/*/bin/java; do
    [ -n "$candidate" ] && [ -x "$candidate" ] || continue
    home=$(dirname "$(dirname "$candidate")")
    if [ -f "$home/lib/libawt_xawt.so" ]; then
      echo "$candidate"
      return 0
    fi
  done
  return 1
}

if ! JAVA_BIN=$(pick_java); then
  echo "DSH Connect: no Java runtime with GUI (AWT/X11) support found." >&2
  echo "Install a headful JRE, not the headless one:  sudo apt install openjdk-17-jre" >&2
  exit 1
fi

# ---- HiDPI ---------------------------------------------------------------------------------
# `dsh-connect --scale 2` forces the UI scale for this run (also DSH_UI_SCALE=2).
SCALE_OVERRIDE=""
ARGS=""
while [ $# -gt 0 ]; do
  case "$1" in
    --scale) SCALE_OVERRIDE="${2:-}"; shift 2 ;;
    --scale=*) SCALE_OVERRIDE="${1#*=}"; shift ;;
    *) ARGS="$ARGS $(printf '%s' "$1" | sed "s/'/'\\''/g")"; shift ;;
  esac
done
set -- $ARGS
# AWT under XWayland does not learn the Wayland scale factor, so the window comes up at 1x and
# everything looks tiny on a 2x panel. Detect the session scale and hand it to AWT; override with
# DSH_UI_SCALE=1.5 when the guess is wrong.
detect_ui_scale() {
  if [ -n "$SCALE_OVERRIDE" ]; then echo "$SCALE_OVERRIDE"; return; fi
  if [ -n "${DSH_UI_SCALE:-}" ]; then echo "$DSH_UI_SCALE"; return; fi
  # Panel native resolution straight from sysfs: works on Wayland where XWayland reports logical
  # sizes and no desktop-specific scale is exported to X clients.
  modes_file=$(ls /sys/class/drm/card*/card*/modes 2>/dev/null | head -1)
  if [ -n "$modes_file" ]; then
    native=$(head -1 "$modes_file" 2>/dev/null)
    case "$native" in
      [0-9]*x[0-9]*)
        w=${native%x*}; h=${native#*x}
        case "$w" in *[!0-9]*) w=0 ;; esac
        case "$h" in *[!0-9]*) h=0 ;; esac
        if [ "$w" -ge 2100 ] && [ "$h" -ge 1300 ]; then echo "2"; return; fi
        if [ "$w" -ge 3840 ]; then echo "2"; return; fi
        if [ "$w" -ge 1600 ]; then echo "1.5"; return; fi
        echo "1"; return ;;
    esac
  fi
  if [ -n "${GDK_SCALE:-}" ]; then echo "$GDK_SCALE"; return; fi
  if [ -n "${QT_SCALE_FACTOR:-}" ]; then echo "$QT_SCALE_FACTOR"; return; fi
  if command -v kreadconfig6 >/dev/null 2>&1; then
    s=$(kreadconfig6 --file kscreenrc --group KScreen --key ScaleFactor 2>/dev/null) && [ -n "$s" ] && echo "$s" && return
  fi
  if command -v kreadconfig5 >/dev/null 2>&1; then
    s=$(kreadconfig5 --file kscreenrc --group KScreen --key ScaleFactor 2>/dev/null) && [ -n "$s" ] && echo "$s" && return
  fi
  if command -v gsettings >/dev/null 2>&1; then
    s=$(gsettings get org.gnome.desktop.interface text-scaling-factor 2>/dev/null) && [ -n "$s" ] && echo "$s" && return
  fi
  if command -v xrdb >/dev/null 2>&1; then
    s=$(xrdb -query 2>/dev/null | awk '/Xft\.dpi/ {printf "%.2f", $2/96; exit}') && [ -n "$s" ] && echo "$s" && return
  fi
  # Plasma 6 keeps per-screen scale in ~/.local/share/kscreen/*.json
  s=$(find "$HOME/.local/share/kscreen" -name '*.json' -exec grep -ho '"scale": *[0-9.]*' {} + 2>/dev/null | sed 's/.*: *//' | sort -n | tail -1)
  [ -n "$s" ] && [ "$s" != "0" ] && echo "$s" && return
  # Last resort: a pixel heuristic. 2508x1672, 2560x1600 etc. are HiDPI panels where AWT sees 1x.
  if command -v xrandr >/dev/null 2>&1; then
    width=$(xrandr --current 2>/dev/null | awk '/ connected primary/ {split($4,a,"x"); print a[1]; exit}')
    [ -z "$width" ] && width=$(xrandr --current 2>/dev/null | awk '/ connected/ {split($3,a,"x"); print a[1]; exit}')
    case "$width" in
      ''|*[!0-9]*) : ;;
      *) if [ "$width" -ge 2100 ]; then echo "2"; return; fi
         if [ "$width" -ge 1600 ]; then echo "1.5"; return; fi ;;
    esac
  fi
  echo "1"
}
UI_SCALE=$(detect_ui_scale)
case "$UI_SCALE" in
  ''|*[!0-9.]*) UI_SCALE=1 ;;
esac
# An Xft.dpi of 96 detects as "1.00"; passing that would pin AWT to 1x and suppress the app's own
# panel-resolution detection. Only pass values that are meaningfully above 1.
if awk "BEGIN{exit !($UI_SCALE > 1.05)}" 2>/dev/null; then
  UI_SCALE_ARG="-Dsun.java2d.uiScale=$UI_SCALE"
else
  UI_SCALE_ARG=""
fi

if [ -z "${DISPLAY:-}" ] && [ -n "${WAYLAND_DISPLAY:-}" ]; then
  for socket in /tmp/.X11-unix/X*; do
    [ -e "$socket" ] && DISPLAY=":${socket##*X}" && export DISPLAY && break
  done
  if [ -z "${DISPLAY:-}" ]; then
    echo "DSH Connect: this Wayland session has no XWayland display." >&2
    echo "Java AWT cannot run on bare Wayland (JDK 17 has no native Wayland backend)." >&2
    echo "Install and enable XWayland:  sudo apt install xwayland" >&2
    exit 1
  fi
fi

exec "$JAVA_BIN" -XX:+UseG1GC --add-opens java.desktop/sun.awt.X11=ALL-UNNAMED -Djava.awt.headless=false $UI_SCALE_ARG -cp "$DIR/lib/*" com.labteto.dshmobile.desktop.MainKt "$@"
LAUNCH
chmod 755 "$ROOT/opt/dsh-connect/bin/dsh-connect"
ln -s /opt/dsh-connect/bin/dsh-connect "$ROOT/usr/bin/dsh-connect"

cat > "$ROOT/usr/share/applications/dsh-connect.desktop" <<'DESKTOP'
[Desktop Entry]
Type=Application
Name=DSH Connect
GenericName=DeepSeek Harness Client
Comment=Drive a DeepSeek Harness from your desktop
Exec=dsh-connect
Icon=dsh-connect
Terminal=false
Categories=Development;Network;Utility;
StartupNotify=true
StartupWMClass=DSH-Connect
DESKTOP
cp "$REPO/desktop/src/main/resources/dsh-res/icon.png" \
   "$ROOT/usr/share/icons/hicolor/256x256/apps/dsh-connect.png" 2>/dev/null || true

INSTALLED_KB=$(du -sk "$ROOT" | cut -f1)
cat > "$ROOT/DEBIAN/control" <<CONTROL
Package: dsh-connect
Version: $VERSION
Section: net
Priority: optional
Architecture: amd64
Installed-Size: $INSTALLED_KB
Depends: default-jre | openjdk-17-jre | openjdk-21-jre, libgl1, libx11-6, libxext6, libxi6, libxtst6, libxrender1, libfreetype6
Recommends: xwayland
Maintainer: zzChumo <zzChumo@users.noreply.github.com>
Description: DSH Connect - DeepSeek Harness desktop client
 Android app ported to Compose Desktop (a Windows-oriented port; this Linux
 package is built from the same source tree). It reuses the original
 project's libraries, icons and locale resources.
CONTROL

chmod 755 "$WORK" "$ROOT" "$ROOT/DEBIAN"
chmod -R a+rX "$ROOT"
mkdir -p "$(dirname "$OUT")"
dpkg-deb --root-owner-group -Zxz --build "$ROOT" "$OUT" >/dev/null
rm -rf "$WORK"
echo "deb: $OUT"
echo "size: $(stat -c%s "$OUT") bytes"
