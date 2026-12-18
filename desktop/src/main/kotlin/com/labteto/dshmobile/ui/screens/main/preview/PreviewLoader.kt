package com.labteto.dshmobile.ui.screens.main.preview

import android.content.Context
import com.labteto.dshmobile.R
import com.labteto.dshmobile.core.session.effectiveWorkingDirectory
import com.labteto.dshmobile.core.wire.DshApiClient
import com.labteto.dshmobile.core.wire.RpcResult
import com.labteto.dshmobile.core.wire.dto.WorkspaceByteRange
import com.labteto.dshmobile.core.wire.dto.WorkspaceByteReadOptions
import com.labteto.dshmobile.core.wire.dto.WorkspaceFileRange
import com.labteto.dshmobile.core.wire.dto.WorkspaceFileStat
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.ui.screens.main.ComposerKey
import com.labteto.dshmobile.ui.screens.main.PreviewTab
import com.labteto.dshmobile.ui.screens.main.requireValue
import com.labteto.dshmobile.ui.screens.main.workspacePath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.OutputStream

/** The window a copy is streamed in; the same size the wire's byte range defaults to. */
private const val SAVE_WINDOW = 256 * 1024

/**
 * Whether a refusal from the host means "this file is bigger than I will send". The host does not
 * publish a dedicated code, so the wording of the code and message is all there is to go on.
 */
internal fun looksTooLarge(code: String, message: String?): Boolean {
    val text = (code + " " + message.orEmpty()).lowercase()
    return "too-large" in text || "too large" in text || "toolarge" in text || "exceeds" in text
}

private val WINDOWS_DRIVE_REGEX = Regex("^[A-Za-z]:[/\\\\]")

/**
 * Computes fallback candidate paths for a relative [requestedPath] when the session's active
 * [effectiveCwd] (e.g. a configured working directory or worktree) sits inside or differs from
 * [workspaceRoot]. Models frequently emit links relative to their working directory (e.g.
 * `art/xxx.png`), whereas `workspaceFiles/stat` and `workspaceFiles/readBytes` resolve relative
 * paths against the workspace root.
 */
internal fun workingDirectoryFallbackPaths(
    requestedPath: String,
    workspaceRoot: String?,
    effectiveCwd: String?,
): List<String> {
    val trimmedReq = requestedPath.trim()
    if (trimmedReq.isEmpty() ||
        trimmedReq.startsWith("/") ||
        trimmedReq.startsWith("\\") ||
        WINDOWS_DRIVE_REGEX.containsMatchIn(trimmedReq)
    ) {
        return emptyList()
    }
    val eff = effectiveCwd?.trim()?.replace('\\', '/')?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        ?: return emptyList()
    val root = workspaceRoot?.trim()?.replace('\\', '/')?.trimEnd('/')?.takeIf { it.isNotEmpty() }
    val req = workspacePath(trimmedReq).takeIf { it != "." } ?: return emptyList()
    val candidates = LinkedHashSet<String>(2)
    val ignoreCase = root != null && WINDOWS_DRIVE_REGEX.containsMatchIn(root)
    if (root != null && eff.startsWith("$root/", ignoreCase = ignoreCase)) {
        val relDir = eff.substring(root.length + 1).trim('/')
        if (relDir.isNotEmpty()) {
            // A link that already carries the working directory is not prefixed a second time
            // (neither as a workspace path nor as an absolute host path).
            if (req.equals(relDir, ignoreCase = ignoreCase) ||
                req.startsWith("$relDir/", ignoreCase = ignoreCase)
            ) {
                return emptyList()
            }
            candidates.add("$relDir/$req")
        }
    }
    if (root == null || !eff.equals(root, ignoreCase = ignoreCase)) {
        candidates.add("$eff/$req")
    }
    return candidates.toList()
}

/**
 * Desktop counterpart of [PreviewLoader]: brings one [PreviewTab] up to date from the host
 * (`workspaceFileStat`, `workspaceFileReadBytes`, `workspaceFileRead`) and saves a copy to a local [File].
 */
internal class PreviewLoader(
    private val store: SessionStore,
    private val key: ComposerKey,
    private val tab: PreviewTab,
    private val context: Context,
    private val scope: CoroutineScope,
    private val onDirectory: (String) -> Unit,
) {
    /** The stat the read in flight is working from, once it has one. Only touched on the scope's thread. */
    private var reading: WorkspaceFileStat? = null

    @Volatile
    private var resolvedPath: String = tab.path

    /**
     * Loads what is missing; with [more], the next page of a paged text file.
     *
     * Reloads automatically if the tab's stat was invalidated while a read was in flight.
     */
    fun load(more: Boolean = false) {
        if (tab.busy) return
        tab.busy = true
        tab.error = null
        scope.launch {
            var startOver = false
            try {
                run(more)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tab.error = e.message ?: context.getString(R.string.panel_failed)
            } finally {
                startOver = reading != null && tab.stat == null
                reading = null
                tab.busy = false
            }
            if (startOver) {
                forget()
                load()
            }
        }
    }

    /** Forgets what was loaded and reads the file again immediately. */
    fun refresh() {
        forget()
        tab.stat = null
        load()
    }

    private fun forget() {
        tab.error = null
        tab.text = null
        tab.bytes = null
        resolvedPath = tab.path
    }

    private suspend fun statWithWorkingDirectoryFallback(api: DshApiClient): RpcResult<WorkspaceFileStat> {
        val primary = api.workspaceFileStat(key.sessionId, resolvedPath)
        if (primary !is RpcResult.Err || primary.error.code != "workspace-file/not-found") {
            return primary
        }
        val session = store.sessions.value.firstOrNull { it.sessionId == key.sessionId }
        val projections = store.currentConversation.value
            ?.takeIf { store.currentSessionId.value == key.sessionId }
            ?.projections
        val effectiveCwd = effectiveWorkingDirectory(projections, session?.cwd)
        val candidates = workingDirectoryFallbackPaths(
            requestedPath = tab.path,
            workspaceRoot = session?.cwd,
            effectiveCwd = effectiveCwd,
        )
        for (candidate in candidates) {
            val attempt = api.workspaceFileStat(key.sessionId, candidate)
            if (attempt !is RpcResult.Err || attempt.error.code != "workspace-file/not-found") {
                resolvedPath = candidate
                return attempt
            }
        }
        return primary
    }

    private suspend fun run(more: Boolean) {
        val api = store.apiForHost(key.host) ?: error(context.getString(R.string.common_offline))
        val statResult = statWithWorkingDirectoryFallback(api)
        // A reference guessed to be a file that names a folder (`.github`): browse it.
        if (statResult is RpcResult.Err && statResult.error.code == "workspace-file/not-regular-file" &&
            ((statResult.error.details as? JsonObject)?.get("kind") as? JsonPrimitive)?.content == "directory"
        ) {
            onDirectory(resolvedPath)
            return
        }
        val stat = statResult.requireValue()
        val changed = stat.version != tab.stat?.version
        if (changed) {
            tab.text = null
            tab.bytes = null
            tab.head = null
            tab.nextLine = 1
            tab.eof = false
            tab.tooLarge = false
            tab.capped = false
            tab.detail = null
            // A type read from the bytes may be different for new bytes; one from the name is not.
            if (tab.type?.sniffed == true) tab.type = null
        }
        tab.stat = stat
        reading = stat
        var type = tab.type ?: detectFileType(resolvedPath)
        if (type == null) {
            val head = readHead(api)
            tab.head = head
            type = detectFileType(resolvedPath, null, head) ?: FileType(PreviewKind.Binary, "bin", sniffed = true)
        }
        tab.type = type
        when (type.source) {
            PreviewSource.Bytes -> loadBytes(api, stat)
            PreviewSource.Head -> if (tab.head == null) tab.head = readHead(api)
            PreviewSource.Text -> if (type.needsWholeText) loadWhole(api, stat) else loadPage(api, stat, more, changed)
        }
    }

    private suspend fun readHead(api: DshApiClient): ByteArray =
        api.workspaceFileReadBytes(
            key.sessionId, resolvedPath, WorkspaceByteReadOptions(range = WorkspaceByteRange(0, HEAD_BYTES)),
        ).requireValue().data

    private suspend fun loadBytes(api: DshApiClient, stat: WorkspaceFileStat) {
        if (tab.bytes != null || tab.tooLarge) return
        if ((stat.bytes ?: 0) > MAX_PREVIEW_BYTES) {
            tab.tooLarge = true
            return
        }
        val result = api.workspaceFileReadBytes(key.sessionId, resolvedPath)
        if (result is RpcResult.Err && looksTooLarge(result.error.code, result.error.message)) {
            tab.tooLarge = true
            return
        }
        val data = result.requireValue()
        if (data.version != stat.version) error(context.getString(R.string.panel_changed))
        if (data.data.size > MAX_PREVIEW_BYTES) {
            tab.tooLarge = true
            return
        }
        tab.bytes = data.data
        tab.eof = true
    }

    /** A document that only means something whole (JSON, a notebook): one read, never a page at a time. */
    private suspend fun loadWhole(api: DshApiClient, stat: WorkspaceFileStat) {
        if (tab.text != null || tab.tooLarge) return
        if ((stat.bytes ?: 0) > MAX_PREVIEW_TEXT) {
            tab.tooLarge = true
            return
        }
        val result = api.workspaceFileReadBytes(key.sessionId, resolvedPath)
        if (result is RpcResult.Err && looksTooLarge(result.error.code, result.error.message)) {
            tab.tooLarge = true
            return
        }
        val data = result.requireValue()
        if (data.version != stat.version) error(context.getString(R.string.panel_changed))
        if (data.data.size > MAX_PREVIEW_TEXT) {
            tab.tooLarge = true
            return
        }
        tab.text = String(data.data, Charsets.UTF_8)
        tab.eof = true
    }

    private suspend fun loadPage(api: DshApiClient, stat: WorkspaceFileStat, more: Boolean, changed: Boolean) {
        if (tab.tooLarge || (tab.text != null && !more)) return
        val data = api.workspaceFileRead(key.sessionId, resolvedPath, WorkspaceFileRange(tab.nextLine)).requireValue()
        if (data.version != stat.version) error(context.getString(R.string.panel_changed))
        val current = tab.text.orEmpty()
        if (current.length + data.text.length > MAX_PREVIEW_TEXT) {
            // Nothing shown yet means the very first page is over the cap; otherwise stop growing.
            if (current.isEmpty()) tab.tooLarge = true else tab.capped = true
            return
        }
        tab.text = if (more && !changed) current + "\n" + data.text else data.text
        tab.nextLine = data.offset + data.lines
        tab.eof = data.eof || data.lines == 0
    }

    /**
     * Writes the file to [target] on disk. Bytes already in the tab are written as they are;
     * otherwise the file is streamed from the host a window at a time, so a file over the preview
     * cap can still be saved.
     */
    suspend fun saveTo(target: File): Boolean = withContext(Dispatchers.IO) {
        tab.saving = true
        val existed = target.exists()
        try {
            target.parentFile?.mkdirs()
            target.outputStream().use { stream ->
                val loaded = tab.bytes
                if (loaded != null) stream.write(loaded) else streamTo(stream)
            }
            true
        } catch (e: CancellationException) {
            if (!existed) runCatching { target.delete() }
            throw e
        } catch (_: Exception) {
            if (!existed) runCatching { target.delete() }
            false
        } finally {
            tab.saving = false
        }
    }

    private suspend fun streamTo(out: OutputStream) {
        val api = store.apiForHost(key.host) ?: error(context.getString(R.string.common_offline))
        val version = tab.stat?.version
        var offset = 0L
        while (true) {
            val data = api.workspaceFileReadBytes(
                key.sessionId, resolvedPath, WorkspaceByteReadOptions(range = WorkspaceByteRange(offset, SAVE_WINDOW)),
            ).requireValue()
            if (version != null && data.version != version) error(context.getString(R.string.panel_changed))
            if (data.data.isEmpty()) break
            out.write(data.data)
            offset += data.data.size
            if (data.eof) break
        }
    }
}
