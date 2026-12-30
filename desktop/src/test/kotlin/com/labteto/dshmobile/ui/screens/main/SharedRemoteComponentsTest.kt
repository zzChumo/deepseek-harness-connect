package com.labteto.dshmobile.ui.screens.main

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.ui.theme.DshTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.swing.SwingUtilities
import javax.xml.parsers.DocumentBuilderFactory

@OptIn(ExperimentalComposeUiApi::class)
class SharedRemoteComponentsTest {

    private fun collectTexts(node: SemanticsNode, out: MutableList<String> = mutableListOf()): List<String> {
        node.config.getOrNull(SemanticsProperties.Text)?.forEach { out += it.text }
        node.children.forEach { collectTexts(it, out) }
        return out
    }

    private fun loadStrings(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length)
            .map { nodes.item(it) }
            .associate { it.attributes.getNamedItem("name").nodeValue to it.textContent }
    }

    @Test
    fun remoteConnectionActionRowRendersWideAndNarrowWithoutError() {
        SwingUtilities.invokeAndWait {
            for (width in listOf(420, 240, 160)) {
                val scene = ImageComposeScene(width = width, height = 180, density = Density(1f)) {
                    DshTheme {
                        RemoteConnectionActionRow(
                            disconnectEnabled = true,
                            reconnectEnabled = true,
                            onDisconnect = {},
                            onReconnect = {},
                            modifier = Modifier.width(width.dp),
                        )
                    }
                }
                try {
                    scene.render(0L)
                    assertTrue("Expected semantics owners at width=$width", scene.semanticsOwners.isNotEmpty())
                } finally {
                    scene.close()
                }
            }
        }
    }

    @Test
    fun disconnectConfirmDialogAndAutoConnectSwitchesRenderCleanly() {
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(width = 420, height = 400, density = Density(1f)) {
                DshTheme {
                    Column {
                        AutoConnectSwitches(
                            autoConnectLast = true,
                            autoConnectLan = false,
                            autoConnectLoopback = true,
                            onToggleLast = {},
                            onToggleLan = {},
                            onToggleLoopback = {},
                            showDividers = true,
                        )
                        AutoConnectSwitches(
                            autoConnectLast = false,
                            autoConnectLan = true,
                            autoConnectLoopback = false,
                            onToggleLast = {},
                            onToggleLan = {},
                            onToggleLoopback = {},
                            showDividers = false,
                        )
                    }
                    DisconnectConfirmDialog(onConfirm = {}, onDismiss = {})
                }
            }
            try {
                scene.render(0L)
                val texts = scene.semanticsOwners.flatMap { collectTexts(it.rootSemanticsNode) }
                assertNotNull(texts.firstOrNull { it.isNotBlank() })
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun crossModuleStringsExistOnlyInSharedUiAndCapitalizeHarness() {
        val appRes = File("../app/src/main/res")
        val sharedRes = File("../sharedUi/src/commonMain/composeResources")
        val locales = appRes.listFiles()!!.filter { File(it, "strings.xml").exists() }.sortedBy { it.name }
        assertEquals(11, locales.size)

        val movedKeys = setOf(
            "remote_reconnect",
            "remote_copy_address",
            "settings_connection_disconnect",
            "settings_connection_disconnect_confirm",
            "settings_connection_disconnect_message",
            "connect_auto_last",
            "connect_auto_lan",
            "connect_auto_loopback",
            "connect_auto_start_loopback",
            "connect_auto_start_loopback_hint",
        )
        val lowercaseHarness = Regex("(?<![A-Za-z0-9_])harness(?:es)?(?![A-Za-z0-9_])")
        val capitalizedAppKeys = setOf(
            "hs_title",
            "remote_section_switch_host",
            "remote_switch_another",
            "remote_switch_host_empty",
            "remote_pref_confirm_disconnect_hint",
            "runtime_card_title",
            "runtime_termux_heading",
            "connect_loopback_title",
            "settings_termux",
            "settings_termux_status",
            "settings_readonly_banner",
            "settings_forget_hosts",
            "plugins_empty",
        )

        locales.forEach { dir ->
            val combinedApp = mutableMapOf<String, String>()
            dir.listFiles()!!.filter { it.name.startsWith("strings") && it.name.endsWith(".xml") }.forEach { xml ->
                val map = loadStrings(xml)
                val overlap = movedKeys.intersect(map.keys)
                assertTrue("Duplicate moved keys in ${dir.name}/${xml.name}: $overlap", overlap.isEmpty())
                combinedApp.putAll(map)
            }
            capitalizedAppKeys.forEach { key ->
                val value = combinedApp[key]
                if (value != null) {
                    assertFalse("Lowercase harness in ${dir.name}/$key: $value", lowercaseHarness.containsMatchIn(value))
                }
            }

            val sharedMap = loadStrings(File(sharedRes, "${dir.name}/strings.xml"))
            val missing = movedKeys - sharedMap.keys
            assertTrue("Missing moved keys in sharedUi/${dir.name}: $missing", missing.isEmpty())
            (movedKeys + "connect_auto_relay").forEach { key ->
                val value = sharedMap.getValue(key)
                assertTrue("Blank sharedUi/${dir.name}/$key", value.isNotBlank())
                assertFalse("Lowercase harness in sharedUi/${dir.name}/$key: $value", lowercaseHarness.containsMatchIn(value))
            }
        }
    }
}
