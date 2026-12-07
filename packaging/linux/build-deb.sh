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

java_major_version() {
  ver=$("$1" -version 2>&1 | awk -F'"' '/version/ {print $2; exit}')
  major=$(printf '%s' "$ver" | cut -d. -f1)
  case "$major" in
    1) printf '%s' "$ver" | cut -d. -f2 ;;
    [0-9]*) printf '%s' "$major" ;;
    *) echo 0 ;;
  esac
}

pick_java() {
  path_java=$(command -v java 2>/dev/null || true)
  for candidate in "${JAVA_HOME:+$JAVA_HOME/bin/java}" "$path_java" /usr/bin/java /usr/lib/jvm/*/bin/java; do
    [ -n "$candidate" ] && [ -x "$candidate" ] || continue
    real=$(readlink -f "$candidate" 2>/dev/null || printf '%s' "$candidate")
    home=$(dirname "$(dirname "$real")")
    [ -f "$home/lib/libawt_xawt.so" ] || continue
    major=$(java_major_version "$real")
    if [ "${major:-0}" -ge 17 ]; then
      echo "$real"
      return 0
    fi
  done
  return 1
}

if ! JAVA_BIN=$(pick_java); then
  echo "DSH Connect: no headful Java 17+ runtime (with AWT/X11) found." >&2
  echo "Install a headful JRE, not the headless one:  sudo apt install openjdk-17-jre" >&2
  exit 1
fi

# ---- HiDPI ---------------------------------------------------------------------------------
# `dsh-connect --scale 2` forces the UI scale for this run (also DSH_UI_SCALE=2).
SCALE_OVERRIDE=""
PASS_COUNT=0
TOTAL_ARGS=$#
i=0
while [ "$i" -lt "$TOTAL_ARGS" ]; do
  i=$((i + 1))
  arg=$1
  shift
  case "$arg" in
    --scale)
      if [ "$i" -lt "$TOTAL_ARGS" ]; then
        SCALE_OVERRIDE=$1
        shift
        i=$((i + 1))
      else
        echo "DSH Connect: --scale requires a numeric argument" >&2
        exit 2
      fi
      ;;
    --scale=*)
      SCALE_OVERRIDE=${arg#*=}
      ;;
    *)
      set -- "$@" "$arg"
      PASS_COUNT=$((PASS_COUNT + 1))
      ;;
  esac
done

# Explicit `--scale <N>` sets `DSH_UI_SCALE` so Main.kt's unified GNOME/Wayland/KDE/X11 scale
# detection applies it before AWT initializes (and rounds fractional values safely for OpenJDK X11).
if [ -n "$SCALE_OVERRIDE" ]; then
  DSH_UI_SCALE="$SCALE_OVERRIDE"
  export DSH_UI_SCALE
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

exec "$JAVA_BIN" -XX:+UseG1GC --add-opens java.desktop/sun.awt.X11=ALL-UNNAMED --add-opens java.desktop/sun.awt=ALL-UNNAMED --add-opens java.desktop/sun.awt.im=ALL-UNNAMED -Djava.awt.headless=false -cp "$DIR/lib/*" com.labteto.dshmobile.desktop.MainKt "$@"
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
