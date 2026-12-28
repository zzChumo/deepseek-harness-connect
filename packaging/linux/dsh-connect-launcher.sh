#!/bin/sh
# Shared POSIX launcher template for DSH Connect on Linux (.deb and AppImage).
#
# Java's AWT (and therefore Compose Desktop on JDK 17) has no native Wayland backend: it needs
# X11, which on a Wayland session means XWayland. This script finds a *headful* JRE (the -headless
# packages ship no libawt_xawt.so at all) and points AWT at the XWayland display when the session
# only exports WAYLAND_DISPLAY.
__DIR_SETUP__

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

exec "$JAVA_BIN" \
  -Xms64m \
  -Xmx768m \
  -XX:+UseG1GC \
  -XX:+UseStringDeduplication \
  -XX:MinHeapFreeRatio=10 \
  -XX:MaxHeapFreeRatio=30 \
  -XX:G1PeriodicGCInterval=60000 \
  -XX:+G1PeriodicGCInvokesConcurrent \
  --add-opens java.desktop/java.awt=ALL-UNNAMED \
  --add-opens java.desktop/sun.awt.X11=ALL-UNNAMED \
  --add-opens java.desktop/sun.awt=ALL-UNNAMED \
  --add-opens java.desktop/sun.awt.im=ALL-UNNAMED \
  -Djava.awt.headless=false \
  -cp "__LIB_DIR__/desktop.jar:__LIB_DIR__/*" \
  com.labteto.dshmobile.desktop.MainKt "$@"
