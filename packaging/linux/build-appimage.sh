#!/usr/bin/env bash
# Builds the x86_64 AppImage from the staged Linux app image (jars only; a system JRE 17 is used,
# same as the .deb — the AppRun picks a headful JRE and the app handles its own HiDPI scaling).
set -euo pipefail
PKG_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REPO="$(cd "$PKG_DIR/.." && pwd)"
APP_SRC="${APP_SRC:-$REPO/desktop/build/linux/app}"
RUNTIME="${RUNTIME:-$PKG_DIR/cache/runtime-x86_64}"
OUT="${OUT:-$PKG_DIR/out/DSH-Connect-dev-x86_64.AppImage}"
VERSION="${VERSION:-${DSH_VERSION_NAME:-0.0.0-dev}}"
LAUNCHER_TEMPLATE="$PKG_DIR/linux/dsh-connect-launcher.sh"
# shellcheck source=../version.sh
source "$PKG_DIR/version.sh"
if [[ -d $APP_SRC ]]; then
  dsh_check_app_version "$APP_SRC" "$VERSION"
fi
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

sed \
  -e 's|__DIR_SETUP__|APPDIR="${APPDIR:-$(dirname "$(readlink -f "$0")")}"|' \
  -e 's|__LIB_DIR__|$APPDIR/usr/lib/dsh-connect/lib|g' \
  "$LAUNCHER_TEMPLATE" > "$APPDIR/AppRun"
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
X-GNOME-UsesNotifications=true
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
