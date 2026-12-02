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
# AppImage entry point: pick a headful JRE 17 (the -headless packages ship no AWT X11 library).
APPDIR="${APPDIR:-$(dirname "$(readlink -f "$0")")}"
JAVA=""
for candidate in "${JAVA_HOME:+$JAVA_HOME/bin/java}" /usr/bin/java /usr/lib/jvm/*/bin/java; do
  [ -n "$candidate" ] && [ -x "$candidate" ] || continue
  home=$(dirname "$(dirname "$candidate")")
  if [ -f "$home/lib/libawt_xawt.so" ]; then JAVA="$candidate"; break; fi
done
if [ -z "$JAVA" ]; then
  echo "DSH Connect: no headful Java 17 found. Install one: sudo apt install openjdk-17-jre" >&2
  exit 1
fi
exec "$JAVA" --add-opens java.desktop/sun.awt.X11=ALL-UNNAMED -cp "$APPDIR/usr/lib/dsh-connect/lib/*" com.labteto.dshmobile.desktop.MainKt "$@"
LAUNCH
chmod 755 "$APPDIR/AppRun"

cat > "$APPDIR/dsh-connect.desktop" <<DESKTOP
[Desktop Entry]
Type=Application
Name=DSH-Connect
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
