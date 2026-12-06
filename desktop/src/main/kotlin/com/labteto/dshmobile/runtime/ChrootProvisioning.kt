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

    private fun shQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    fun script(
        rootfs: File,
        uid: Int,
        gid: Int,
        nodeVersion: String,
        preservedUserDataDir: File? = null,
    ): String {
        val raw = rootfs.absolutePath
        val qRoot = shQuote(raw)
        val qResolv = shQuote("$raw/etc/resolv.conf")
        val qOptNode = shQuote("$raw/opt/node")
        val qOptNodeSlash = shQuote("$raw/opt/node/")
        val qUsrBinDsh = shQuote("$raw/usr/local/bin/dsh")
        val qOptBinDsh = shQuote("$raw/opt/node/bin/dsh")
        val qRootHome = shQuote("$raw/root")
        val qWorkspaces = shQuote("$raw/workspaces")
        val curlFlags = "-fsSL --retry 3 --connect-timeout 15 --max-time 300 --speed-limit 10240 --speed-time 30"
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
            appendLine("rm -rf $qRoot")
            appendLine("mkdir -p $qRoot")
            appendLine("debootstrap --variant=minbase --include=ca-certificates,xz-utils,curl \"\$SUITE\" $qRoot \"\$MIRROR\"")
            appendLine("cp -L /etc/resolv.conf $qResolv")
            appendLine("tmp=\$(mktemp -d)")
            appendLine("curl $curlFlags 'https://nodejs.org/dist/v$nodeVersion/node-v$nodeVersion-linux-x64.tar.xz' -o \"\$tmp/node.tar.xz\" || curl $curlFlags 'https://npmmirror.com/mirrors/node/v$nodeVersion/node-v$nodeVersion-linux-x64.tar.xz' -o \"\$tmp/node.tar.xz\"")
            appendLine("tar -xJf \"\$tmp/node.tar.xz\" -C \"\$tmp\"")
            appendLine("mkdir -p $qOptNode")
            appendLine("cp -a \"\$tmp/node-v$nodeVersion-linux-x64/.\" $qOptNodeSlash")
            appendLine("rm -rf \"\$tmp\"")
            appendLine("chroot $qRoot /usr/bin/env -i HOME=/root PATH=/opt/node/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin /bin/sh -c 'npm install -g --prefix /usr/local --no-audit --no-fund --fetch-retries=5 @deepseek-ai/dsh@latest || npm install -g --prefix /usr/local --no-audit --no-fund --fetch-retries=5 --registry=https://registry.npmmirror.com @deepseek-ai/dsh@latest'")
            appendLine("if [ ! -e $qUsrBinDsh ] && [ -e $qOptBinDsh ]; then ln -sf /opt/node/bin/dsh $qUsrBinDsh; fi")
            appendLine("mkdir -p $qRootHome $qWorkspaces")
            if (preservedUserDataDir != null) {
                val qPreserved = shQuote(preservedUserDataDir.absolutePath)
                val qPreservedRoot = shQuote(File(preservedUserDataDir, "root").absolutePath)
                val qPreservedWorkspaces = shQuote(File(preservedUserDataDir, "workspaces").absolutePath)
                appendLine("if [ -d $qPreservedRoot ]; then cp -a $qPreservedRoot/. $qRootHome/; fi")
                appendLine("if [ -d $qPreservedWorkspaces ]; then cp -a $qPreservedWorkspaces/. $qWorkspaces/; fi")
                appendLine("rm -rf $qPreserved")
            }
            appendLine("chown -R $uid:$gid $qRootHome $qWorkspaces")
        }
    }

    /**
     * Removes the root-owned chroot rootfs safely via `pkexec`. When [keepUserData] is true,
     * `/root` and `/workspaces` are preserved into [preservedUserDataDir] (owned by [uid]:[gid])
     * before removing [rootfs] so user sessions and workspaces are never lost.
     */
    fun uninstallScript(
        rootfs: File,
        preservedUserDataDir: File,
        keepUserData: Boolean,
        uid: Int,
        gid: Int,
    ): String {
        val qRoot = shQuote(rootfs.absolutePath)
        val qRootHome = shQuote(File(rootfs, "root").absolutePath)
        val qWorkspaces = shQuote(File(rootfs, "workspaces").absolutePath)
        val qPreserved = shQuote(preservedUserDataDir.absolutePath)
        val qPreservedRoot = shQuote(File(preservedUserDataDir, "root").absolutePath)
        val qPreservedWorkspaces = shQuote(File(preservedUserDataDir, "workspaces").absolutePath)
        return buildString {
            appendLine("set -eu")
            if (keepUserData) {
                appendLine("if [ -d $qRoot ]; then")
                appendLine("  mkdir -p $qPreserved")
                appendLine("  if [ -d $qRootHome ]; then rm -rf $qPreservedRoot && mv $qRootHome $qPreservedRoot; fi")
                appendLine("  if [ -d $qWorkspaces ]; then rm -rf $qPreservedWorkspaces && mv $qWorkspaces $qPreservedWorkspaces; fi")
                appendLine("  chown -R $uid:$gid $qPreserved")
                appendLine("  rm -rf $qRoot")
                appendLine("fi")
            } else {
                appendLine("rm -rf $qRoot $qPreserved")
            }
        }
    }
}
