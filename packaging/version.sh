#!/usr/bin/env bash
# Shared by the packaging scripts.
#
# The displayed version is compiled into the app image (`BuildConfig.VERSION_NAME`, generated from
# `DSH_VERSION_NAME` by `:desktop:stage*App`), so the staged image can report it. A package stamped
# with a different number would install an app whose Settings shows a stale one; the scripts source
# this file and refuse to build that mismatch.

# Prints the version the staged app image was built with (empty when the image has no `desktop.jar`).
dsh_app_version() {
  local app_src=$1
  local jar="$app_src/lib/desktop.jar"
  [[ -f $jar ]] || return 0
  unzip -p "$jar" dsh-version.properties 2>/dev/null | sed -n 's/^version=//p' | head -n1
}

# Exits non-zero when the staged app was built with a version other than the one being packaged.
dsh_check_app_version() {
  local app_src=$1
  local expected=$2
  local staged
  staged=$(dsh_app_version "$app_src") || return 0
  [[ -z $staged ]] && return 0
  [[ $staged == "$expected" ]] && return 0
  printf 'ERROR: the staged app reports %s, this build is %s.\n' "$staged" "$expected" >&2
  printf '       re-run :desktop:stageWindowsApp / :desktop:stageLinuxApp with DSH_VERSION_NAME=%s\n' \
    "$expected" >&2
  exit 1
}
