#!/usr/bin/env bash
# Builds the x86_64 AppImage from the staged Linux app image (jars only; a system JRE 17 is used,
# same as the .deb — the AppRun picks a headful JRE and the app handles its own HiDPI scaling).
set -euo pipefail
PKG_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REPO="$(cd "$PKG_DIR/.." && pwd)"
APP_SRC="${APP_SRC:-$REPO/desktop/build/linux/app}"
RUNTIME="${RUNTIME:-$PKG_DIR/cache/runtime-x86_64}"
OUT="${OUT:-$PKG_DIR/out/DSH-Connect-0.19.3-hidpi2-x86_64.AppImage}"
VERSION="${VERSION:-0.19.3+hidpi2}"
WORK="$(mktemp -d)"
APPDIR="$WORK/DSH-Connect.AppDir"

[[ -f "$RUNTIME" ]] || { echo "AppImage runtime missing: $RUNTIME" >&2; exit 1; }
mkdir -p "$APPDIR/usr/lib/dsh-connect/lib" "$APPDIR/usr/lib/dsh-connect/sherpa-onnx/models"
cp -a "$APP_SRC/lib/." "$APPDIR/usr/lib/dsh-connect/lib/"

if [[ -d "$PKG_DIR/cache/sherpa-onnx/linux-x64" ]]; then
  cp -a "$PKG_DIR/cache/sherpa-onnx/linux-x64/." "$APPDIR/usr/lib/dsh-connect/sherpa-onnx/"
  [[ -f "$PKG_DIR/cache/sherpa-onnx/model.int8.onnx" ]] && cp "$PKG_DIR/cache/sherpa-onnx/model.int8.onnx" "$APPDIR/usr/lib/dsh-connect/sherpa-onnx/models/"
  [[ -f "$PKG_DIR/cache/sherpa-onnx/tokens.txt" ]] && cp "$PKG_DIR/cache/sherpa-onnx/tokens.txt" "$APPDIR/usr/lib/dsh-connect/sherpa-onnx/models/"
fi
cp "$REPO/desktop/src/main/resources/dsh-res/icon.png" "$APPDIR/dsh-connect.png"

cat > "$APPDIR/AppRun" <<'LAUNCH'
#!/bin/sh
# AppImage entry point: pick a headful JRE 17+ (the -headless packages ship no AWT X11 library).
APPDIR="${APPDIR:-$(dirname "$(readlink -f "$0")")}"
java_major_version() {
  ver=$("$1" -version 2>&1 | awk -F'"' '/version/ {print $2; exit}')
  major=$(printf '%s' "$ver" | cut -d. -f1)
  case "$major" in
    1) printf '%s' "$ver" | cut -d. -f2 ;;
    [0-9]*) printf '%s' "$major" ;;
    *) echo 0 ;;
  esac
}
JAVA=""
path_java=$(command -v java 2>/dev/null || true)
for candidate in "${JAVA_HOME:+$JAVA_HOME/bin/java}" "$path_java" /usr/bin/java /usr/lib/jvm/*/bin/java; do
  [ -n "$candidate" ] && [ -x "$candidate" ] || continue
  real=$(readlink -f "$candidate" 2>/dev/null || printf '%s' "$candidate")
  home=$(dirname "$(dirname "$real")")
  [ -f "$home/lib/libawt_xawt.so" ] || continue
  major=$(java_major_version "$real")
  if [ "${major:-0}" -ge 17 ]; then JAVA="$real"; break; fi
done
if [ -z "$JAVA" ]; then
  echo "DSH Connect: no headful Java 17+ runtime found. Install one: sudo apt install openjdk-17-jre" >&2
  exit 1
fi
SCALE_OVERRIDE=""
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
      ;;
  esac
done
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
exec "$JAVA" -XX:+UseG1GC --add-opens java.desktop/sun.awt.X11=ALL-UNNAMED --add-opens java.desktop/sun.awt=ALL-UNNAMED --add-opens java.desktop/sun.awt.im=ALL-UNNAMED -Djava.awt.headless=false -cp "$APPDIR/usr/lib/dsh-connect/lib/*" com.labteto.dshmobile.desktop.MainKt "$@"
LAUNCH
chmod 755 "$APPDIR/AppRun"

cat > "$APPDIR/dsh-connect.desktop" <<DESKTOP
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
X-AppImage-Version=$VERSION
DESKTOP

chmod 755 "$WORK" "$APPDIR"
chmod -R a+rX "$APPDIR"
mkdir -p "$(dirname "$OUT")"
mksquashfs "$APPDIR" "$WORK/app.squashfs" -comp zstd -b 131072 -noappend -all-root -quiet >/dev/null
cat "$RUNTIME" "$WORK/app.squashfs" > "$OUT"
chmod 755 "$OUT"
rm -rf "$WORK"
echo "appimage: $OUT"
echo "size: $(stat -c%s "$OUT") bytes"
