#!/usr/bin/env bash
# Builds an amd64 .deb from the staged Linux app image (jars only; the system JRE is a dependency).
set -euo pipefail
PKG_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REPO="$(cd "$PKG_DIR/.." && pwd)"
APP_SRC="${APP_SRC:-$REPO/desktop/build/linux/app}"
OUT="${OUT:-$PKG_DIR/out/DSH-Connect-dev-amd64.deb}"
VERSION="${VERSION:-${DSH_VERSION_NAME:-0.0.0-dev}}"
LAUNCHER_TEMPLATE="$PKG_DIR/linux/dsh-connect-launcher.sh"
PREINST_SCRIPT="$PKG_DIR/linux/deb-preinst.sh"
# shellcheck source=../version.sh
source "$PKG_DIR/version.sh"
if [[ -d $APP_SRC ]]; then
  dsh_check_app_version "$APP_SRC" "$VERSION"
fi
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

sed \
  -e 's|__DIR_SETUP__|DIR=/opt/dsh-connect|' \
  -e 's|__LIB_DIR__|$DIR/lib|g' \
  "$LAUNCHER_TEMPLATE" > "$ROOT/opt/dsh-connect/bin/dsh-connect"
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
X-GNOME-UsesNotifications=true
DESKTOP
cp "$REPO/desktop/src/main/resources/dsh-res/icon.png" \
   "$ROOT/usr/share/icons/hicolor/256x256/apps/dsh-connect.png" 2>/dev/null || true

INSTALLED_KB=$(du -sk "$ROOT" | cut -f1)
# Debian package versions forbid underscores (e.g. 0.25.3-Pre_Release -> 0.25.3-Pre-Release).
DEB_VERSION="${VERSION//_/-}"
cat > "$ROOT/DEBIAN/control" <<CONTROL
Package: dsh-connect
Version: $DEB_VERSION
Section: net
Priority: optional
Architecture: amd64
Installed-Size: $INSTALLED_KB
Depends: default-jre | openjdk-17-jre | openjdk-21-jre, libgl1, libx11-6, libxext6, libxi6, libxtst6, libxrender1, libfreetype6
Recommends: xwayland, libnotify-bin, libglib2.0-bin
Maintainer: zzChumo <zzChumo@users.noreply.github.com>
Description: DSH Connect - DeepSeek Harness desktop client
 Android app ported to Compose Desktop (a Windows-oriented port; this Linux
 package is built from the same source tree). It reuses the original
 project's libraries, icons and locale resources.
CONTROL

chmod 755 "$WORK" "$ROOT" "$ROOT/DEBIAN"
cp "$PREINST_SCRIPT" "$ROOT/DEBIAN/preinst"
chmod 755 "$ROOT/DEBIAN/preinst"
chmod -R a+rX "$ROOT"
mkdir -p "$(dirname "$OUT")"
dpkg-deb --root-owner-group -Zxz --build "$ROOT" "$OUT" >/dev/null
rm -rf "$WORK"
echo "deb: $OUT"
echo "size: $(stat -c%s "$OUT") bytes"
