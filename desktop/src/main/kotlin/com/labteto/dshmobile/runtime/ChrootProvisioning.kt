package com.labteto.dshmobile.runtime

import java.io.File

/**
 * Legacy Linux chroot rootfs cleanup script, run through polkit (`pkexec sh -c <script>`) when
 * uninstalling a root-owned `rootfs/` left behind by older Linux builds.
 */
object ChrootProvisioning {

    private fun shQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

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
