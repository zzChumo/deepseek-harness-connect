package com.labteto.dshmobile.runtime

import java.io.File

/**
 * The one-time Linux rootfs build, run as root through polkit (`pkexec sh -c <script>`).
 *
 * Pure string building, so the exact script is a testable value: the app runs it verbatim, and a
 * change in quoting or control flow is caught by `sh -n` rather than by a failed set-up on a
 * user's machine.
 *
 * It installs debootstrap when missing, picks a suite whose debootstrap script actually exists on
 * this host (Debian and Ubuntu installs differ), builds a minbase rootfs, drops the pinned Node in,
 * installs `@deepseek-ai/dsh` into `/usr/local` inside it, and hands `/root` + `/workspaces` to the
 * invoking user so the unprivileged `dsh web` can write there.
 */
object ChrootProvisioning {

    fun script(rootfs: File, uid: Int, gid: Int, nodeVersion: String): String {
        val path = rootfs.absolutePath
        return buildString {
            appendLine("set -eu")
            appendLine("export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
            appendLine("export DEBIAN_FRONTEND=noninteractive")
            appendLine("if ! command -v debootstrap >/dev/null 2>&1 || ! command -v curl >/dev/null 2>&1 || ! command -v xz >/dev/null 2>&1; then")
            appendLine("  apt-get update -qq")
            appendLine("  apt-get install -y -qq debootstrap ca-certificates curl xz-utils")
            appendLine("fi")
            appendLine("SUITE=''; MIRROR=''")
            appendLine("for s in trixie bookworm stable; do")
            appendLine("  if [ -f \"/usr/share/debootstrap/scripts/\$s\" ]; then SUITE=\"\$s\"; MIRROR='http://deb.debian.org/debian'; break; fi")
            appendLine("done")
            appendLine("if [ -z \"\$SUITE\" ]; then")
            appendLine("  for s in noble jammy focal; do")
            appendLine("    if [ -f \"/usr/share/debootstrap/scripts/\$s\" ]; then SUITE=\"\$s\"; MIRROR='http://archive.ubuntu.com/ubuntu'; break; fi")
            appendLine("  done")
            appendLine("fi")
            appendLine("if [ -z \"\$SUITE\" ]; then echo 'No supported debootstrap suite script found' >&2; exit 1; fi")
            appendLine("echo \"Using debootstrap suite=\$SUITE mirror=\$MIRROR\"")
            appendLine("rm -rf '$path'")
            appendLine("mkdir -p '$path'")
            appendLine("debootstrap --variant=minbase --include=ca-certificates,xz-utils,curl \"\$SUITE\" '$path' \"\$MIRROR\"")
            appendLine("cp -L /etc/resolv.conf '$path/etc/resolv.conf'")
            appendLine("tmp=\$(mktemp -d)")
            appendLine("curl -fsSL --retry 3 'https://nodejs.org/dist/v$nodeVersion/node-v$nodeVersion-linux-x64.tar.xz' -o \"\$tmp/node.tar.xz\" || curl -fsSL --retry 3 'https://npmmirror.com/mirrors/node/v$nodeVersion/node-v$nodeVersion-linux-x64.tar.xz' -o \"\$tmp/node.tar.xz\"")
            appendLine("tar -xJf \"\$tmp/node.tar.xz\" -C \"\$tmp\"")
            appendLine("mkdir -p '$path/opt/node'")
            appendLine("cp -a \"\$tmp/node-v$nodeVersion-linux-x64/.\" '$path/opt/node/'")
            appendLine("rm -rf \"\$tmp\"")
            appendLine("chroot '$path' /usr/bin/env -i HOME=/root PATH=/opt/node/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin /bin/sh -c 'npm install -g --prefix /usr/local --no-audit --no-fund --fetch-retries=5 @deepseek-ai/dsh@latest || npm install -g --prefix /usr/local --no-audit --no-fund --fetch-retries=5 --registry=https://registry.npmmirror.com @deepseek-ai/dsh@latest'")
            appendLine("if [ ! -e '$path/usr/local/bin/dsh' ] && [ -e '$path/opt/node/bin/dsh' ]; then ln -sf /opt/node/bin/dsh '$path/usr/local/bin/dsh'; fi")
            appendLine("mkdir -p '$path/root' '$path/workspaces'")
            appendLine("chown -R $uid:$gid '$path/root' '$path/workspaces'")
        }
    }
}
