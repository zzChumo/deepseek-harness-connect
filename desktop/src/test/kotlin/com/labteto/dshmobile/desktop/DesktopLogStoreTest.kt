package com.labteto.dshmobile.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class DesktopLogStoreTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun `strips trailing NUL bytes on startup and ensures newline before next line`() {
        val log = File(tempDir.root, "app.log")
        val prefix = "2026-11-25T23:36:12Z loop state=CONNECTED"
        // Simulate ext4 zero-fill across a 4 KiB+ tail without trailing newline.
        log.writeBytes(prefix.toByteArray(Charsets.UTF_8) + ByteArray(4500))

        val store = DesktopLogStore { tempDir.root }
        store.append("app.log", "2026-11-28T07:26:35Z uiScale=2.0\n", sync = true)

        val bytes = log.readBytes()
        assertFalse(bytes.contains(0.toByte()))
        assertEquals(
            "$prefix\n2026-11-28T07:26:35Z uiScale=2.0\n",
            bytes.toString(Charsets.UTF_8),
        )
    }

    @Test
    fun `truncates file consisting purely of NUL bytes`() {
        val log = File(tempDir.root, "app.log")
        log.writeBytes(ByteArray(512))

        val store = DesktopLogStore { tempDir.root }
        store.append("app.log", "fresh-start\n")

        assertEquals("fresh-start\n", log.readText(Charsets.UTF_8))
    }

    @Test
    fun `strips embedded NUL characters from incoming log messages`() {
        val store = DesktopLogStore { tempDir.root }
        store.append("app.log", "device=\u0000麦克风\u0000 ready\n")

        val bytes = File(tempDir.root, "app.log").readBytes()
        assertFalse(bytes.contains(0.toByte()))
        assertEquals("device=麦克风 ready\n", bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun `rotates oversized log to single backup on first open`() {
        val log = File(tempDir.root, "app.log")
        val oldBackup = File(tempDir.root, "app.log.1")
        oldBackup.writeText("ancient-backup\n", Charsets.UTF_8)
        log.writeBytes("old-session-line\n".toByteArray(Charsets.UTF_8) + ByteArray(64))

        val store = DesktopLogStore(maxBytes = 10L) { tempDir.root }
        store.append("app.log", "new-session-line\n")
        store.append("app.log", "second-line\n")

        assertEquals("old-session-line\n", oldBackup.readText(Charsets.UTF_8))
        assertEquals("new-session-line\nsecond-line\n", log.readText(Charsets.UTF_8))
    }

    @Test
    fun `serializes concurrent writes as valid UTF-8 lines`() {
        val store = DesktopLogStore { tempDir.root }
        val threads = 6
        val perThread = 40
        val pool = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(threads)
        for (t in 0 until threads) {
            pool.submit {
                try {
                    for (i in 0 until perThread) {
                        store.append("net.log", "t=$t i=$i 中文\n")
                    }
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await()
        pool.shutdown()
        store.syncOpened()

        val log = File(tempDir.root, "net.log")
        assertTrue(log.isFile)
        val lines = log.readLines(Charsets.UTF_8)
        assertEquals(threads * perThread, lines.size)
        assertFalse(log.readBytes().contains(0.toByte()))
    }
}
