#!/bin/sh
# Debian preinst maintainer script: stop running DSH Connect instances before
# installing or upgrading package files under /opt/dsh-connect.
set -eu

case "${1:-}" in
  install|upgrade) ;;
  *) exit 0 ;;
esac

# Collect our own ancestor PIDs so dpkg/apt/sudo/shell can never be targeted.
ancestors=" $$ "
cur=$$
depth=0
while [ "$depth" -lt 32 ]; do
  depth=$((depth + 1))
  ppid=$(awk '/^PPid:/ { print $2; exit }' "/proc/$cur/status" 2>/dev/null || true)
  case "$ppid" in
    ''|0|1) break ;;
  esac
  ancestors="${ancestors}${ppid} "
  cur=$ppid
done

is_dsh_connect_pid() {
  pid=$1
  case "$ancestors" in
    *" $pid "*) return 1 ;;
  esac

  exe=$(readlink "/proc/$pid/exe" 2>/dev/null || true)
  case "$exe" in
    /opt/dsh-connect/*) return 0 ;;
  esac

  [ -r "/proc/$pid/cmdline" ] || return 1
  if tr '\0' '\n' < "/proc/$pid/cmdline" 2>/dev/null | awk '
    NR == 1 { argv0 = $0 }
    NR == 2 { argv1 = $0 }
    $0 == "com.labteto.dshmobile.desktop.MainKt" { has_main = 1 }
    END {
      if (argv0 ~ /^\/opt\/dsh-connect\//) exit 0
      if (argv1 == "/opt/dsh-connect/bin/dsh-connect" || argv1 == "/usr/bin/dsh-connect") exit 0
      if (has_main && argv0 ~ /(^|\/)java$/) exit 0
      exit 1
    }
  '; then
    return 0
  fi
  return 1
}

find_targets() {
  for entry in /proc/[0-9]*; do
    [ -d "$entry" ] || continue
    pid=${entry#/proc/}
    if is_dsh_connect_pid "$pid"; then
      printf '%s\n' "$pid"
    fi
  done
}

pids=$(find_targets)
[ -n "$pids" ] || exit 0

echo "Stopping running DSH Connect process(es): $(printf '%s' "$pids" | tr '\n' ' ')"
for pid in $pids; do
  kill -TERM "$pid" 2>/dev/null || true
done

# Wait up to ~3 seconds for graceful shutdown.
ticks=0
while [ "$ticks" -lt 15 ]; do
  alive=""
  for pid in $pids; do
    if kill -0 "$pid" 2>/dev/null && is_dsh_connect_pid "$pid"; then
      alive="${alive}${pid} "
    fi
  done
  [ -n "$alive" ] || exit 0
  sleep 0.2 2>/dev/null || sleep 1
  ticks=$((ticks + 1))
done

# Force-kill any remaining DSH Connect instances.
for pid in $pids; do
  if kill -0 "$pid" 2>/dev/null && is_dsh_connect_pid "$pid"; then
    kill -KILL "$pid" 2>/dev/null || true
  fi
done

# Wait briefly for the kernel to reap the processes before dpkg unpacks.
ticks=0
while [ "$ticks" -lt 5 ]; do
  alive=""
  for pid in $pids; do
    if kill -0 "$pid" 2>/dev/null && is_dsh_connect_pid "$pid"; then
      alive="${alive}${pid} "
    fi
  done
  [ -n "$alive" ] || exit 0
  sleep 0.2 2>/dev/null || sleep 1
  ticks=$((ticks + 1))
done

exit 0
