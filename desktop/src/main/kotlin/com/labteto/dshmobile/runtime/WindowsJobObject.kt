package com.labteto.dshmobile.runtime

import com.labteto.dshmobile.desktop.DesktopRuntime
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary

/**
 * Windows Job Object with `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`.
 *
 * Every local harness `node.exe` child process is assigned to this process-wide Job Object.
 * If DSH Connect exits normally, crashes, or is force-killed from Task Manager, the Windows
 * kernel automatically terminates the assigned `node.exe` and its entire descendant tree the
 * moment the Job handle closes — preventing orphaned processes from holding port 3080.
 */
internal object WindowsJobObject {

    private const val JOB_OBJECT_EXTENDED_LIMIT_INFORMATION_CLASS = 9
    private const val JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x00002000
    private const val PROCESS_SET_QUOTA = 0x0100
    private const val PROCESS_TERMINATE = 0x0001
    private const val X64_EXTENDED_LIMIT_INFO_SIZE = 144

    private interface Kernel32Job : StdCallLibrary {
        fun CreateJobObjectW(lpJobAttributes: Pointer?, lpName: Pointer?): Pointer?
        fun SetInformationJobObject(
            hJob: Pointer,
            jobObjectInformationClass: Int,
            lpJobObjectInformation: Pointer,
            cbJobObjectInformationLength: Int,
        ): Boolean
        fun OpenProcess(dwDesiredAccess: Int, bInheritHandle: Boolean, dwProcessId: Int): Pointer?
        fun AssignProcessToJobObject(hJob: Pointer, hProcess: Pointer): Boolean
        fun CloseHandle(hObject: Pointer): Boolean
    }

    private val kernel32: Kernel32Job? by lazy {
        if (!Platform.isWindows()) null
        else runCatching { Native.load("kernel32", Kernel32Job::class.java) }.getOrNull()
    }

    private val jobHandle: Pointer? by lazy {
        val k32 = kernel32 ?: return@lazy null
        runCatching {
            val hJob = k32.CreateJobObjectW(null, null) ?: return@runCatching null
            // JOBOBJECT_EXTENDED_LIMIT_INFORMATION on x64 is 144 bytes;
            // BasicLimitInformation.LimitFlags (DWORD) sits at byte offset 16.
            val info = Memory(X64_EXTENDED_LIMIT_INFO_SIZE.toLong())
            info.clear()
            info.setInt(16L, JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE)
            val ok = k32.SetInformationJobObject(
                hJob,
                JOB_OBJECT_EXTENDED_LIMIT_INFORMATION_CLASS,
                info,
                X64_EXTENDED_LIMIT_INFO_SIZE,
            )
            if (!ok) {
                k32.CloseHandle(hJob)
                DesktopRuntime.logEvent("windows job object: SetInformationJobObject failed")
                null
            } else {
                DesktopRuntime.logEvent("windows job object: created with KILL_ON_JOB_CLOSE")
                hJob
            }
        }.onFailure {
            DesktopRuntime.logEvent("windows job object: init failed: ${it.message}")
        }.getOrNull()
    }

    /** Assigns [pid] to the Job Object so the OS kills it if this app exits or crashes. */
    fun assign(pid: Long) {
        if (!Platform.isWindows() || pid <= 0L) return
        val k32 = kernel32 ?: return
        val hJob = jobHandle ?: return
        runCatching {
            val hProc = k32.OpenProcess(PROCESS_SET_QUOTA or PROCESS_TERMINATE, false, pid.toInt())
            if (hProc == null) {
                DesktopRuntime.logEvent("windows job object: OpenProcess($pid) failed")
                return@runCatching
            }
            try {
                val ok = k32.AssignProcessToJobObject(hJob, hProc)
                DesktopRuntime.logEvent("windows job object: assign pid=$pid ok=$ok")
            } finally {
                k32.CloseHandle(hProc)
            }
        }.onFailure {
            DesktopRuntime.logEvent("windows job object: assign($pid) threw: ${it.message}")
        }
    }
}
