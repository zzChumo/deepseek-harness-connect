#!/usr/bin/env bash
# =============================================================================
#  DSH Connect - Windows x86_64 single-file installer build (Linux cross-build)
#
#  Pipeline:
#    1. download Temurin JRE 17 (Windows x64 zip) into cache/ if not cached
#    2. stage app/ (placeholder app + complete JRE, or a real app-image via APP_SRC)
#    3. compile the single-file NSIS installer (64-bit stub) into out/
#    4. verify the PE header (PE32+ / machine x86-64) and write checksums
#
#  Usage:
#    ./build-installer.sh                # placeholder app + full JRE, cached JRE
#    FULL_JRE=0 ./build-installer.sh     # small JRE subset (fast, ~6.6 MB exe)
#    ./build-installer.sh --clean        # wipe build/ + out/, keep JRE cache
#    APP_SRC=/path/to/app-image ./build-installer.sh
#
#  Requirements: bash, curl, python3, sha256sum, file, makensis >= 3.08,
#                and a JDK >= 17 (only for the placeholder app).
# =============================================================================
set -euo pipefail
umask 022

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
PKG_DIR=$SCRIPT_DIR
# shellcheck source=version.sh
source "$PKG_DIR/version.sh"
CACHE_DIR=$PKG_DIR/cache
BUILD_DIR=$PKG_DIR/build
OUT_DIR=$PKG_DIR/out
NSI_FILE=$PKG_DIR/installer/DSH-Connect.nsi
ICON_ICO=${ICON_ICO:-$PKG_DIR/icon/DSH-Connect.ico}

# ------------------------------------------------------------------ defaults --
PRODUCT_VERSION=${PRODUCT_VERSION:-${DSH_VERSION_NAME:-0.0.0-test}}
VI_VERSION=${VI_VERSION:-0.0.0.0}
COMPRESSOR=${COMPRESSOR:-zlib}
JRE_URL=${JRE_URL:-https://api.adoptium.net/v3/binary/latest/17/ga/windows/x64/jre/hotspot/normal/eclipse}
JRE_ZIP=${JRE_ZIP:-$CACHE_DIR/temurin17-jre-win-x64.zip}
JRE_SHA_FILE=${JRE_SHA_FILE:-$JRE_ZIP.sha256}
OUT_FILE=${OUT_FILE:-$OUT_DIR/DSH-Connect-Setup-test.exe}
APP_NAME="DSH Connect"
PLACEHOLDER_EXE="DSH Mobile.exe"
STAGE_DIR=$BUILD_DIR/stage
APP_STAGE=$STAGE_DIR/app
APP_SRC=${APP_SRC:-}
JRE_DIR_NAME=""
KEEP_BUILD=${KEEP_BUILD:-1}
SMOKE_TEST=${SMOKE_TEST:-1}
# 1 = complete Temurin runtime (default: realistic app-image payload);
# 0 = small JRE subset for a fast iteration / tiny installer.
FULL_JRE=${FULL_JRE:-1}

# Shortcut target and arguments. Override for a jpackage/Launch4j launcher, e.g.
#   LAUNCHER='app\DSH Connect.exe' LAUNCHER_ARGS='' ./build-installer.sh
if [[ -z ${LAUNCHER+x} ]]; then
  LAUNCHER='app\runtime\bin\javaw.exe'
fi
if [[ -z ${LAUNCHER_ARGS+x} ]]; then
  LAUNCHER_ARGS='-Xms64m -Xmx768m -XX:+UseG1GC -XX:+UseStringDeduplication -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=30 -XX:G1PeriodicGCInterval=60000 -XX:+G1PeriodicGCInvokesConcurrent -jar $\"$INSTDIR\app\app.jar$\"'
fi
if [[ -z ${LAUNCHER_ICON+x} ]]; then
  LAUNCHER_ICON='app\DSH Mobile.exe'
fi

# -------------------------------------------------------------------- helpers --
log()  { printf '[%s] %s\n' "$(date +%H:%M:%S)" "$*"; }
warn() { printf '[%s] WARN: %s\n' "$(date +%H:%M:%S)" "$*" >&2; }
die()  { printf '[%s] ERROR: %s\n' "$(date +%H:%M:%S)" "$*" >&2; exit 1; }

usage() {
  cat <<'EOF'
DSH Connect Windows x86_64 single-file installer build (Linux cross-build)

Usage:
  ./build-installer.sh [--clean]

  --clean   remove build/ and out/ before building (JRE cache is kept)
  --help    show this help

Environment:
  FULL_JRE=1|0           1 (default) = complete Temurin runtime, 0 = small subset
  APP_SRC=<dir>          use a real app-image instead of the placeholder
  LAUNCHER=<rel path>    shortcut target under $INSTDIR
                         (default: app\runtime\bin\javaw.exe)
  LAUNCHER_ARGS=<args>   shortcut args (default: -jar "$INSTDIR\app\app.jar")
  LAUNCHER_ICON=<rel>    shortcut/icon path (default: app\DSH Mobile.exe)
  OUT_FILE=<path>        installer output (default: out/DSH-Connect-Setup-test.exe)
  PRODUCT_VERSION=...    display version (default: 0.0.0-test)
  VI_VERSION=...         four-part PE version (default: 0.0.0.0)
  JRE_URL=...            Adoptium API URL
  JRE_ZIP=...            cached JRE zip path
  JRE_SHA256=...         pin the expected JRE zip hash
  SMOKE_TEST=0|1         run the placeholder jar on the local JDK (default: 1)
  KEEP_BUILD=0|1         keep build/ after the build (default: 1)

Requirements: bash, curl, python3, sha256sum, file, makensis >= 3.08,
              and a JDK >= 17 (only used for the placeholder app).
EOF
}

CLEAN=0
while (($#)); do
  case $1 in
    --clean) CLEAN=1 ;;
    -h|--help) usage; exit 0 ;;
    *) die "unknown argument: $1 (see --help)" ;;
  esac
  shift
done

need() { command -v "$1" >/dev/null 2>&1 || die "missing dependency: $1 ($2)"; }
need bash "shell"
need python3 "apt-get install -y python3"
need sha256sum "coreutils"
need file "apt-get install -y file"
need makensis "apt-get update && apt-get install -y nsis"

# NSIS >= 3.08 is required for the 64-bit (amd64-unicode) stub used by the
# "Target amd64-unicode" directive.
NSIS_VERSION_RAW=$(makensis -VERSION 2>/dev/null || true)
NSIS_VERSION=${NSIS_VERSION_RAW#v}
# Debian-style versions look like "3.08-2": drop the package revision first.
NSIS_VERSION_CORE=${NSIS_VERSION%%-*}
NSIS_MAJOR=${NSIS_VERSION_CORE%%.*}
NSIS_REST=${NSIS_VERSION_CORE#*.}
NSIS_MINOR=${NSIS_REST%%.*}
[[ $NSIS_MAJOR =~ ^[0-9]+$ && $NSIS_MINOR =~ ^[0-9]+$ ]] \
  || die "cannot parse makensis version: '$NSIS_VERSION_RAW'"
# "3.08-2" -> major=3, minor="08"; strip leading zeros before arithmetic.
NSIS_MAJOR=$((10#$NSIS_MAJOR))
NSIS_MINOR=$((10#$NSIS_MINOR))
if (( NSIS_MAJOR < 3 || (NSIS_MAJOR == 3 && NSIS_MINOR < 8) )); then
  die "NSIS >= 3.08 required for 64-bit installers (found $NSIS_VERSION). Install a newer nsis package."
fi
log "makensis: $NSIS_VERSION"

NSISDIR_DETECTED=$(makensis -HDRINFO 2>/dev/null | tr ',' '\n' | sed -n 's/^NSISDIR=//p' | head -1)
if [[ -n $NSISDIR_DETECTED && ! -f "$NSISDIR_DETECTED/Stubs/lzma_solid-amd64-unicode" ]]; then
  warn "NSIS amd64 stub not found under $NSISDIR_DETECTED/Stubs"
fi

# --------------------------------------------------------------- JDK lookup --
find_jdk() {
  local candidates=() c
  if [[ -n ${JAVA_HOME:-} && -x $JAVA_HOME/bin/javac ]]; then
    candidates+=("$JAVA_HOME")
  fi
  candidates+=(/usr/lib/jvm/java-17-openjdk-arm64 /usr/lib/jvm/java-17-* /usr/lib/jvm/*)
  if command -v javac >/dev/null 2>&1; then
    c=$(readlink -f "$(command -v javac)")
    candidates+=("$(dirname "$(dirname "$c")")")
  fi
  for c in "${candidates[@]}"; do
    if [[ -x $c/bin/javac && -x $c/bin/jar && -x $c/bin/java ]]; then
      echo "$c"
      return 0
    fi
  done
  return 1
}

# ------------------------------------------------------------- JRE download ---
write_jre_sha() {
  sha256sum "$JRE_ZIP" \
    | awk -v n="$(basename -- "$JRE_ZIP")" '{print $1 "  " n}' > "$JRE_SHA_FILE"
}

download_jre() {
  mkdir -p "$CACHE_DIR"

  # Verify a previously cached zip against its stored hash.
  if [[ -f $JRE_ZIP && -f $JRE_SHA_FILE ]]; then
    local have want
    have=$(sha256sum "$JRE_ZIP" | awk '{print $1}')
    want=$(awk 'NR==1{print $1}' "$JRE_SHA_FILE")
    if [[ $have != "$want" ]]; then
      warn "cached JRE zip hash mismatch (file corrupt); re-downloading"
      rm -f -- "$JRE_ZIP" "$JRE_SHA_FILE"
    fi
  fi

  if [[ ! -f $JRE_ZIP ]]; then
    log "Downloading Temurin JRE 17 (Windows x64) from: $JRE_URL"
    local tmp=$JRE_ZIP.part
    rm -f -- "$tmp"
    curl -fL --retry 3 --retry-delay 5 --connect-timeout 30 --progress-bar \
      -o "$tmp" "$JRE_URL" || die "JRE download failed"
    local size
    size=$(stat -c%s "$tmp")
    (( size > 20000000 )) || { rm -f -- "$tmp"; die "downloaded JRE zip is suspiciously small ($size bytes)"; }
    mv -- "$tmp" "$JRE_ZIP"
    write_jre_sha
    log "cached JRE zip: $JRE_ZIP"
  else
    log "using cached JRE zip: $JRE_ZIP"
  fi

  JRE_SHA=$(sha256sum "$JRE_ZIP" | awk '{print $1}')
  if [[ -n ${JRE_SHA256:-} ]]; then
    [[ ${JRE_SHA256,,} == "$JRE_SHA" ]] || die "JRE SHA256 mismatch: expected ${JRE_SHA256}, got $JRE_SHA"
    log "JRE SHA256 pinned check OK"
  fi
  log "JRE zip sha256: $JRE_SHA"
  if [[ ! -f $JRE_SHA_FILE ]]; then
    write_jre_sha
  fi
}

# Extract the JRE into app/runtime/. In "subset" mode only release plus
# bin/*.exe and bin/*.dll (including bin/server/jvm.dll) are copied, which keeps
# the placeholder test installer small while still exercising long paths, spaces
# and many files. "full" mode copies the complete runtime (a real app-image).
extract_jre() {
  local zip=$1 dest=$2 mode=${3:-subset}
  python3 - "$zip" "$dest" "$mode" <<'PY'
import os
import sys
import zipfile

zip_path, dest, mode = sys.argv[1], sys.argv[2], sys.argv[3]
with zipfile.ZipFile(zip_path) as zf:
    entries = [n for n in zf.namelist() if not n.endswith('/')]
    if not entries:
        sys.exit('JRE zip is empty')
    top = entries[0].split('/', 1)[0]
    if not any(n.endswith('/bin/javaw.exe') for n in entries):
        sys.exit('JRE zip does not contain bin/javaw.exe')
    if mode == 'full':
        wanted = entries
    else:
        wanted = [
            n for n in entries
            if n == f'{top}/release'
            or (n.startswith(f'{top}/bin/') and n.endswith(('.exe', '.dll')))
        ]
    for name in wanted:
        rel = name[len(top) + 1:]
        target = os.path.join(dest, rel)
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with zf.open(name) as src, open(target, 'wb') as dst:
            dst.write(src.read())
    print(f'extracted {len(wanted)} files from {top} ({mode} mode)')
PY
}

# ----------------------------------------------------------- placeholder app --
build_placeholder_jar() {
  local jdk=$1
  local src=$PKG_DIR/placeholder-app/src/com/dshconnect/PlaceholderApp.java
  local classes=$BUILD_DIR/classes
  [[ -f $src ]] || die "placeholder source not found: $src"

  local jver
  jver=$("$jdk/bin/javac" -version 2>&1 | awk '{print $2}')
  local jmajor=${jver%%.*}
  [[ $jmajor =~ ^[0-9]+$ ]] || die "cannot parse javac version: $jver"
  (( jmajor >= 17 )) || die "JDK >= 17 required (found $jver at $jdk)"
  log "JDK: $jdk ($jver)"

  rm -rf -- "$classes"
  mkdir -p -- "$classes"
  "$jdk/bin/javac" --release 17 -encoding UTF-8 -d "$classes" "$src"
  "$jdk/bin/jar" --create --file "$APP_STAGE/app.jar" \
    --main-class com.dshconnect.PlaceholderApp -C "$classes" .
  log "built placeholder app.jar ($(stat -c%s "$APP_STAGE/app.jar") bytes)"

  if [[ $SMOKE_TEST == 1 ]]; then
    local out
    out=$("$jdk/bin/java" -jar "$APP_STAGE/app.jar" --smoke-test 2>&1) \
      || die "placeholder app.jar smoke test failed: $out"
    [[ $out == *"DSH Connect packaging placeholder is running"* ]] \
      || die "unexpected smoke test output: $out"
    log "placeholder app.jar smoke test OK (Linux JDK, same bytecode as Windows)"
  fi
}

# ---------------------------------------------------------------- PE verify ---
verify_pe() {
  local exe=$1
  local desc
  desc=$(file -b "$exe")
  log "file: $desc"
  [[ $desc == *"PE32+ executable"* ]] || die "not a PE32+ executable: $desc"
  [[ $desc == *"x86-64"* ]]       || die "not an x86-64 PE: $desc"

  python3 - "$exe" <<'PY'
import struct
import sys

path = sys.argv[1]
with open(path, 'rb') as fh:
    data = fh.read(16384)
if data[:2] != b'MZ':
    sys.exit('missing MZ signature')
e_lfanew = struct.unpack_from('<I', data, 0x3C)[0]
if data[e_lfanew:e_lfanew + 4] != b'PE\0\0':
    sys.exit('missing PE signature')
machine = struct.unpack_from('<H', data, e_lfanew + 4)[0]
sections = struct.unpack_from('<H', data, e_lfanew + 6)[0]
opt = e_lfanew + 24
magic = struct.unpack_from('<H', data, opt)[0]
subsystem = struct.unpack_from('<H', data, opt + 68)[0]
image_size = struct.unpack_from('<I', data, opt + 56)[0]
if machine != 0x8664:
    sys.exit(f'bad machine 0x{machine:04x}, expected 0x8664 (x86-64)')
if magic != 0x20B:
    sys.exit(f'bad optional-header magic 0x{magic:03x}, expected 0x20b (PE32+)')
if subsystem not in (2, 3):
    sys.exit(f'bad subsystem {subsystem}, expected 2 (GUI) or 3 (console)')
print(f'PE: e_lfanew=0x{e_lfanew:x} machine=0x{machine:04x} sections={sections} '
      f'magic=0x{magic:03x} subsystem={subsystem} SizeOfImage={image_size}')
print('PE header OK: PE32+ / x86-64')
PY
}

# ------------------------------------------------------------------- build ----
if (( CLEAN )); then
  log "--clean: removing $BUILD_DIR and $OUT_DIR (JRE cache is kept)"
  rm -rf -- "$BUILD_DIR" "$OUT_DIR"
fi
mkdir -p -- "$CACHE_DIR" "$BUILD_DIR" "$OUT_DIR"

log "product: $APP_NAME $PRODUCT_VERSION"
log "installer: $OUT_FILE"

# 1) stage app/ -----------------------------------------------------------------
rm -rf -- "$STAGE_DIR"
mkdir -p -- "$APP_STAGE"

if [[ -n $APP_SRC ]]; then
  [[ -d $APP_SRC ]] || die "APP_SRC is not a directory: $APP_SRC"
  dsh_check_app_version "$APP_SRC" "$PRODUCT_VERSION"
  log "staging real app-image from APP_SRC=$APP_SRC (JRE download skipped)"
  cp -a -- "$APP_SRC/." "$APP_STAGE/"
  if [[ ! -f "$APP_STAGE/app.jar" && -d "$APP_STAGE/lib" ]]; then
    log "generating bootstrap app.jar for staged app..."
    python3 - "$APP_STAGE" <<'PY'
import os, sys, zipfile
app_stage = sys.argv[1]
lib_dir = os.path.join(app_stage, 'lib')
jars = sorted(
    [f for f in os.listdir(lib_dir) if f.endswith('.jar')],
    key=lambda name: (name != 'desktop.jar', name),
)
cp_entries = ['lib/' + j for j in jars]
manifest_lines = ['Manifest-Version: 1.0', 'Main-Class: com.labteto.dshmobile.desktop.MainKt']
cp_line = 'Class-Path: ' + ' '.join(cp_entries)
while len(cp_line) > 70:
    manifest_lines.append(cp_line[:70])
    cp_line = ' ' + cp_line[70:]
manifest_lines.append(cp_line)
content = '\r\n'.join(manifest_lines) + '\r\n'
target = os.path.join(app_stage, 'app.jar')
with zipfile.ZipFile(target, 'w') as zf:
    zf.writestr('META-INF/MANIFEST.MF', content.encode('utf-8'))
PY
    log "bootstrap app.jar generated ($(stat -c%s "$APP_STAGE/app.jar") bytes)"
  fi
  if [[ -z ${LAUNCHER_ICON+x} || $LAUNCHER_ICON == 'app\DSH Mobile.exe' ]]; then
    ico=$(find "$APP_STAGE" -maxdepth 1 -name "*.ico" -print -quit)
    if [[ -n $ico ]]; then
      LAUNCHER_ICON="app\\$(basename "$ico")"
    else
      LAUNCHER_ICON=$LAUNCHER
    fi
  fi
  if [[ $LAUNCHER == "app\\$PLACEHOLDER_EXE" && -f "$APP_STAGE/runtime/bin/javaw.exe" && ! -f "$APP_STAGE/$PLACEHOLDER_EXE" ]]; then
    cp -- "$APP_STAGE/runtime/bin/javaw.exe" "$APP_STAGE/$PLACEHOLDER_EXE"
  fi
else
  download_jre
  JRE_DIR_NAME=$(python3 - "$JRE_ZIP" <<'PY'
import sys
import zipfile
with zipfile.ZipFile(sys.argv[1]) as zf:
    print(zf.namelist()[0].split('/', 1)[0])
PY
)
  if [[ $FULL_JRE == 1 ]]; then
    log "extracting complete JRE into app/runtime/ (FULL_JRE=1)"
    extract_jre "$JRE_ZIP" "$APP_STAGE/runtime" full
  else
    log "extracting JRE subset into app/runtime/ (FULL_JRE=0)"
    extract_jre "$JRE_ZIP" "$APP_STAGE/runtime" subset
  fi
  JDK_HOME=$(find_jdk) || die "no JDK >= 17 found (set JAVA_HOME)"
  build_placeholder_jar "$JDK_HOME"
  cp -- "$APP_STAGE/runtime/bin/javaw.exe" "$APP_STAGE/$PLACEHOLDER_EXE"
  log "placeholder launcher: app/$PLACEHOLDER_EXE (copy of javaw.exe, $(stat -c%s "$APP_STAGE/$PLACEHOLDER_EXE") bytes)"
fi

[[ -d $APP_STAGE/runtime ]] || warn "app/runtime/ is missing in stage (real app-image?)"
if [[ -z $APP_SRC ]]; then
  [[ -f $APP_STAGE/$PLACEHOLDER_EXE ]] || warn "app/$PLACEHOLDER_EXE is missing in stage"
fi
PAYLOAD_FILES=$(find "$APP_STAGE" -type f | wc -l | tr -d ' ')
PAYLOAD_KB=$(du -sk "$APP_STAGE" | cut -f1)
log "staged app/: $PAYLOAD_FILES files, ${PAYLOAD_KB} KiB"

# 2) compile installer ----------------------------------------------------------
log "compiling NSIS installer (64-bit stub, ${COMPRESSOR} solid)..."
START=$SECONDS
makensis -V3 \
  -DCOMPRESSOR="$COMPRESSOR" \
  -DSTAGE_DIR="$STAGE_DIR" \
  -DOUTFILE="$OUT_FILE" \
  -DPRODUCT_VERSION="$PRODUCT_VERSION" \
  -DVI_VERSION="$VI_VERSION" \
  -DESTIMATED_SIZE_KB="$PAYLOAD_KB" \
  -DLAUNCHER="$LAUNCHER" \
  -DLAUNCHER_ARGS="$LAUNCHER_ARGS" \
  -DLAUNCHER_ICON="$LAUNCHER_ICON" \
  -DMUI_ICON="$ICON_ICO" \
  -DMUI_UNICON="$ICON_ICO" \
  "$NSI_FILE" 2>&1 | tee "$BUILD_DIR/makensis.log"
log "makensis finished in $((SECONDS - START))s"

[[ -f $OUT_FILE ]] || die "installer was not produced: $OUT_FILE"

# 3) verify + record ------------------------------------------------------------
verify_pe "$OUT_FILE"
INSTALLER_SIZE=$(stat -c%s "$OUT_FILE")
INSTALLER_SHA=$(sha256sum "$OUT_FILE" | awk '{print $1}')
log "installer size: $INSTALLER_SIZE bytes ($(( INSTALLER_SIZE / 1024 / 1024 )) MiB)"
log "installer sha256: $INSTALLER_SHA"

if [[ -n $APP_SRC ]]; then
  PAYLOAD_SOURCE="APP_SRC=$APP_SRC"
else
  if [[ $FULL_JRE == 1 ]]; then JRE_MODE_DESC="complete runtime"; else JRE_MODE_DESC="runtime subset"; fi
  PAYLOAD_SOURCE="placeholder app + Temurin JRE 17 ($JRE_MODE_DESC)"
fi

printf '%s  %s\n' "$INSTALLER_SHA" "$(basename -- "$OUT_FILE")" > "$OUT_DIR/SHA256SUMS"
cat > "$OUT_DIR/BUILD-INFO.txt" <<EOF
Product:          $APP_NAME
Product version:  $PRODUCT_VERSION
Installer:        $(basename -- "$OUT_FILE")
Installer size:   $INSTALLER_SIZE bytes
Installer sha256: $INSTALLER_SHA
PE:               PE32+ (x86-64), 64-bit NSIS stub (Target amd64-unicode)
Payload files:    $PAYLOAD_FILES
Payload size:     $PAYLOAD_KB KiB
Payload source:   ${PAYLOAD_SOURCE}
JRE URL:          $JRE_URL
JRE zip:          $JRE_ZIP
JRE version dir:  ${JRE_DIR_NAME:-n/a}
JRE sha256:       ${JRE_SHA:-n/a (APP_SRC used)}
Shortcut target:  \$INSTDIR\\${LAUNCHER}
Shortcut args:    ${LAUNCHER_ARGS}
Shortcut icon:    \$INSTDIR\\${LAUNCHER_ICON}
Build host:       $(uname -s -m)
makensis:         $NSIS_VERSION
Built at:         $(date -u +%Y-%m-%dT%H:%M:%SZ)
EOF

if [[ $KEEP_BUILD != 1 ]]; then
  log "KEEP_BUILD=0: removing build dir"
  rm -rf -- "$BUILD_DIR"
fi

log "done."
log "  installer: $OUT_FILE"
log "  checksums: $OUT_DIR/SHA256SUMS"
log "  build info: $OUT_DIR/BUILD-INFO.txt"
