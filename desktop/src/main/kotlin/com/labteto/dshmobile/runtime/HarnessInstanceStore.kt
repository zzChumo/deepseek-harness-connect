package com.labteto.dshmobile.runtime

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
internal data class HarnessInstanceInfo(
    val pid: Long,
    val port: Int = PortGuard.DEFAULT_PORT,
    val harnessVersion: String = "unknown",
)

/**
 * Persists the running local harness PID (`dsh.pid`) and metadata (`instance.json`) so subsequent
 * app launches can adopt or cleanly stop a harness left behind by an abnormal exit.
 */
internal class HarnessInstanceStore(private val runtimeDir: File) {

    private val pidFile: File get() = File(runtimeDir, "dsh.pid")
    private val instanceFile: File get() = File(runtimeDir, "instance.json")

    fun writePid(pid: Long) {
        runCatching {
            runtimeDir.mkdirs()
            pidFile.writeText(pid.toString())
        }
    }

    fun readPid(): Long? = runCatching {
        pidFile.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()?.takeIf { it > 0L }
    }.getOrNull()

    fun deletePid() {
        runCatching { pidFile.delete() }
    }

    fun writeInstance(info: HarnessInstanceInfo) {
        runCatching {
            runtimeDir.mkdirs()
            instanceFile.writeText(JSON.encodeToString(info))
        }
    }

    fun readInstance(): HarnessInstanceInfo? {
        if (!instanceFile.isFile) return null
        return runCatching {
            JSON.decodeFromString<HarnessInstanceInfo>(instanceFile.readText())
                .takeIf { it.pid > 0L }
        }.getOrNull()
    }

    fun deleteInstance() {
        runCatching { instanceFile.delete() }
    }

    fun clearAll() {
        deletePid()
        deleteInstance()
    }

    /** Every distinct positive PID recorded across `instance.json` and `dsh.pid`. */
    fun recordedPids(): List<Long> = buildList {
        readInstance()?.pid?.takeIf { it > 0L }?.let(::add)
        readPid()?.let(::add)
    }.distinct()

    private companion object {
        val JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }
    }
}
