package com.labteto.dshmobile.ui.screens.main

import com.labteto.dshmobile.core.wire.DshApiClient
import com.labteto.dshmobile.core.wire.RemoteStreamException
import com.labteto.dshmobile.core.wire.RemoteStreamMux
import com.labteto.dshmobile.core.wire.TerminalInputLedger
import com.labteto.dshmobile.core.wire.decodeFromJsonElement
import com.labteto.dshmobile.core.wire.dto.TerminalEnvironment
import com.labteto.dshmobile.core.wire.dto.TerminalFrame
import com.labteto.dshmobile.core.wire.dto.WebTerminalInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal sealed interface TerminalInputCommand {
    data class Data(val text: String) : TerminalInputCommand
    data class Resize(val cols: Int, val rows: Int) : TerminalInputCommand
}

/**
 * Harness terminal stream transport: attaches over `terminal/attach` (duplex with flow control via
 * [TerminalInputLedger]) and falls back to legacy `terminal/follow` + unary writes when the remote
 * harness does not support duplex streams.
 */
internal object TerminalTransport {

    private val NO_DUPLEX = setOf(
        "gateway/method-unavailable",
        "gateway/invocation-unavailable",
        "gateway/arguments-invalid",
        "capability-unavailable",
    )

    suspend fun attachDuplex(
        mux: RemoteStreamMux,
        api: DshApiClient,
        key: ComposerKey,
        terminal: WebTerminalInfo,
        env: TerminalEnvironment,
        emulator: DesktopTerminalEmulator,
        input: Channel<TerminalInputCommand>,
        onFrame: (TerminalFrame, Boolean?) -> Unit,
        onInputRefused: () -> Unit,
        gapMessage: String,
    ): Boolean = coroutineScope {
        val stream = mux.open("terminal/attach", api.terminalAttachArgs(key.sessionId, terminal.id))
        val ledger = TerminalInputLedger(env.maxInputBytes, env.maxBufferedBytes)
        var writable = false
        var cols = terminal.cols
        var rows = terminal.rows
        fun flush() {
            if (!writable) return
            for (command in ledger.drain()) {
                if (!stream.send(command)) error(gapMessage)
            }
        }
        var pump: Job? = null
        try {
            var outputSequence: Long? = null
            while (true) {
                val raw = try {
                    stream.receive()
                } catch (e: RemoteStreamException) {
                    if (outputSequence == null && !e.carrier && e.error.code in NO_DUPLEX) return@coroutineScope false
                    throw e
                } ?: break
                val frame = decodeFromJsonElement(TerminalFrame.serializer(), raw)
                when (frame.type) {
                    "snapshot" -> {
                        outputSequence = frame.sequence
                        ledger.window = frame.inputWindow
                        frame.info?.let {
                            cols = it.cols
                            rows = it.rows
                        }
                        writable = frame.writable == true && frame.info?.state == "running"
                        onFrame(frame, frame.writable == true)
                        emulator.resetAndWrite(cols, rows, frame.screen.orEmpty())
                        if (pump == null) {
                            pump = launch {
                                for (command in input) {
                                    if (!writable) continue
                                    val accepted = when (command) {
                                        is TerminalInputCommand.Data -> ledger.write(command.text)
                                        is TerminalInputCommand.Resize -> {
                                            val c = command.cols.coerceIn(2, env.maxCols)
                                            val r = command.rows.coerceIn(1, env.maxRows)
                                            if (c == cols && r == rows) {
                                                true
                                            } else {
                                                ledger.resize(c, r).also { ok ->
                                                    if (ok) {
                                                        cols = c
                                                        rows = r
                                                        emulator.resize(c, r)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    if (!accepted) onInputRefused() else flush()
                                }
                            }
                        }
                    }
                    "output" -> {
                        val next = frame.sequence ?: error(gapMessage)
                        val previous = outputSequence ?: error(gapMessage)
                        if (next != previous + 1) error(gapMessage)
                        outputSequence = next
                        emulator.write(frame.data.orEmpty())
                    }
                    "state" -> {
                        writable = frame.writable == true && frame.info?.state == "running"
                        onFrame(frame, frame.writable == true)
                        flush()
                    }
                    "ack" -> {
                        if (!ledger.acknowledge(frame.sequence ?: -1)) error(gapMessage)
                        if (frame.refusal != null) {
                            writable = false
                            onFrame(frame, false)
                        }
                        flush()
                    }
                }
            }
            true
        } finally {
            pump?.cancel()
            stream.cancel()
        }
    }

    suspend fun followLegacy(
        mux: RemoteStreamMux,
        api: DshApiClient,
        key: ComposerKey,
        terminal: WebTerminalInfo,
        attachmentId: String,
        env: TerminalEnvironment,
        emulator: DesktopTerminalEmulator,
        input: Channel<TerminalInputCommand>,
        onFrame: (TerminalFrame) -> Unit,
        isWritable: () -> Boolean,
        onInputFailed: (String?) -> Unit,
        gapMessage: String,
        tooLargeMessage: String,
    ) = coroutineScope {
        val pump = launch {
            for (command in input) {
                if (!isWritable()) continue
                try {
                    when (command) {
                        is TerminalInputCommand.Data -> {
                            if (command.text.toByteArray(Charsets.UTF_8).size > env.maxInputBytes) {
                                error(tooLargeMessage)
                            }
                            api.terminalWrite(key.sessionId, terminal.id, attachmentId, command.text).requireValue()
                        }
                        is TerminalInputCommand.Resize -> {
                            val c = command.cols.coerceIn(2, env.maxCols)
                            val r = command.rows.coerceIn(1, env.maxRows)
                            api.terminalResize(key.sessionId, terminal.id, attachmentId, c, r).requireValue()
                            emulator.resize(c, r)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onInputFailed(e.message)
                }
            }
        }
        try {
            var sequence: Long? = null
            mux.openStream("terminal/follow", api.terminalFollowArgs(key.sessionId, terminal.id, attachmentId)).collect { raw ->
                val frame = decodeFromJsonElement(TerminalFrame.serializer(), raw)
                when (frame.type) {
                    "snapshot" -> {
                        sequence = frame.sequence
                        val c = frame.info?.cols ?: terminal.cols
                        val r = frame.info?.rows ?: terminal.rows
                        emulator.resetAndWrite(c, r, frame.screen.orEmpty())
                    }
                    "output" -> {
                        val next = frame.sequence ?: error(gapMessage)
                        if (sequence == null || next != sequence!! + 1) error(gapMessage)
                        sequence = next
                        emulator.write(frame.data.orEmpty())
                    }
                }
                onFrame(frame)
            }
        } finally {
            pump.cancel()
        }
    }
}
