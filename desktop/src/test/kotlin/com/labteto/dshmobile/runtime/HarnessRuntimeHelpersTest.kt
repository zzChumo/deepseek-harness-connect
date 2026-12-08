package com.labteto.dshmobile.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HarnessRuntimeHelpersTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun `HarnessInstanceStore persists typed JSON and deduplicates recorded PIDs`() {
        val store = HarnessInstanceStore(tempDir.root)
        assertNull(store.readInstance())
        assertNull(store.readPid())

        store.writePid(12345L)
        store.writeInstance(HarnessInstanceInfo(pid = 12345L, port = 3085, harnessVersion = "0.25.2"))

        val read = store.readInstance()!!
        assertEquals(12345L, read.pid)
        assertEquals(3085, read.port)
        assertEquals("0.25.2", read.harnessVersion)
        assertEquals(listOf(12345L), store.recordedPids())

        store.writePid(67890L)
        assertEquals(listOf(12345L, 67890L), store.recordedPids())

        store.clearAll()
        assertNull(store.readInstance())
        assertNull(store.readPid())
    }

    @Test
    fun `HarnessProcessLocator matches only real DSH harness command lines`() {
        assertTrue(HarnessProcessLocator.matchesHarnessCmdLine("/usr/bin/node /opt/runtime/node_modules/@deepseek-ai/dsh/lib/bin.js web --port 3080"))
        assertTrue(HarnessProcessLocator.matchesHarnessCmdLine("C:\\runtime\\node.exe C:\\runtime\\lib\\bin.js web"))
        assertTrue(HarnessProcessLocator.matchesHarnessCmdLine("dsh web --no-open"))
        assertFalse(HarnessProcessLocator.matchesHarnessCmdLine("/usr/bin/node /home/user/my-app/server.js"))
        assertFalse(HarnessProcessLocator.matchesHarnessCmdLine("python3 -m http.server 3080"))
    }

    @Test
    fun `parseNetstatListeningPid and parseSsListeningPid extract exact port owner`() {
        val netstat = """
              Proto  Local Address          Foreign Address        State           PID
              TCP    127.0.0.1:30800        0.0.0.0:0              LISTENING       9999
              TCP    127.0.0.1:3080         0.0.0.0:0              ESTABLISHED     8888
              TCP    127.0.0.1:3080         0.0.0.0:0              LISTENING       4321
        """.trimIndent()
        assertEquals(4321L, HarnessProcessLocator.parseNetstatListeningPid(netstat, 3080))
        assertNull(HarnessProcessLocator.parseNetstatListeningPid(netstat, 3081))

        val ss = """
            State  Recv-Q Send-Q Local Address:Port  Peer Address:Port Process
            LISTEN 0      511    127.0.0.1:30800     0.0.0.0:*         users:(("node",pid=9999,fd=19))
            LISTEN 0      511    127.0.0.1:3080      0.0.0.0:*         users:(("node",pid=5432,fd=20))
        """.trimIndent()
        assertEquals(5432L, HarnessProcessLocator.parseSsListeningPid(ss, 3080))
        assertNull(HarnessProcessLocator.parseSsListeningPid(ss, 3081))
    }

    @Test
    fun `NodeDownloader isNodeVersionSupported enforces minimum 24_9_0`() {
        assertTrue(NodeDownloader.isNodeVersionSupported("v24.9.0"))
        assertTrue(NodeDownloader.isNodeVersionSupported("v24.22.3"))
        assertTrue(NodeDownloader.isNodeVersionSupported("v25.0.0"))
        assertFalse(NodeDownloader.isNodeVersionSupported("v24.8.9"))
        assertFalse(NodeDownloader.isNodeVersionSupported("v22.14.0"))
        assertFalse(NodeDownloader.isNodeVersionSupported("not-a-version"))
        assertFalse(NodeDownloader.isNodeVersionSupported(null))
    }

    @Test
    fun `HarnessLogBuffer bounds memory lines and rotates oversized log file`() {
        val dir = tempDir.newFolder("logs")
        val buf = HarnessLogBuffer(dir, maxInMemoryLines = 3, maxLogFileBytes = 64L)
        buf.append("line-1-aaaaaaaaaaaaaaaaaaaa")
        buf.append("line-2-bbbbbbbbbbbbbbbbbbbb")
        buf.append("line-3-cccccccccccccccccccc")
        buf.append("line-4-dddddddddddddddddddd")

        assertEquals("line-2-bbbbbbbbbbbbbbbbbbbb\nline-3-cccccccccccccccccccc\nline-4-dddddddddddddddddddd", buf.tail(10))
        assertTrue("Expected rotated harness.log.prev", File(dir, "harness.log.prev").isFile)
    }
}
