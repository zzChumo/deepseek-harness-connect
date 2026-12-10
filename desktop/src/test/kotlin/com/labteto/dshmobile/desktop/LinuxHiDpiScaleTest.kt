package com.labteto.dshmobile.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinuxHiDpiScaleTest {

    @Test
    fun `parseMutterDisplayConfigScale prefers primary monitor scale`() {
        val sample = """
            (uint32 1, [((int32 0, int32 0, double 2.0, uint32 0, false, []), {})], [(0, 0, 1.5, 0, true, [], {}), (1920, 0, 2.0, 0, false, [], {})], {})
        """.trimIndent()
        assertEquals(1.5, LinuxHiDpiScale.parseMutterDisplayConfigScale(sample)!!, 0.001)
    }

    @Test
    fun `parseMutterDisplayConfigScale falls back to max when no primary flag`() {
        val sample = "[(0, 0, 1.25, 0, false, []), (1920, 0, 2.0, 0, false, [])]"
        assertEquals(2.0, LinuxHiDpiScale.parseMutterDisplayConfigScale(sample)!!, 0.001)
    }

    @Test
    fun `parseGnomeMonitorsXmlScale picks primary logical monitor`() {
        val xml = """
            <monitors version="2">
              <configuration>
                <logicalmonitor>
                  <scale>2</scale>
                </logicalmonitor>
                <logicalmonitor>
                  <scale>1.5</scale>
                  <primary>yes</primary>
                </logicalmonitor>
              </configuration>
            </monitors>
        """.trimIndent()
        assertEquals(1.5, LinuxHiDpiScale.parseGnomeMonitorsXmlScale(xml)!!, 0.001)
    }

    @Test
    fun `parseXrdbXftScale converts dpi relative to 96`() {
        assertEquals(2.0, LinuxHiDpiScale.parseXrdbXftScale("Xft.antialias: 1\nXft.dpi: 192\n")!!, 0.001)
        assertNull(LinuxHiDpiScale.parseXrdbXftScale("Xft.antialias: 1\n"))
    }

    @Test
    fun `parseEdidWidthMm decodes DTD mm width and falls back to basic cm byte`() {
        val edid = ByteArray(128)
        // Valid EDID header: 00 FF FF FF FF FF FF 00
        for (i in 1..6) edid[i] = 0xFF.toByte()
        // Basic horizontal size byte 21 = 34 cm -> 340 mm
        edid[21] = 34
        // Pixel clock == 0 -> uses basic cm fallback
        assertEquals(340, LinuxHiDpiScale.parseEdidWidthMm(edid))

        // Populate DTD pixel clock != 0 and horizontal size = 344 mm (0x158 -> low 0x58, high nibble 0x10)
        edid[54] = 0x01
        edid[66] = 0x58
        edid[68] = 0x10
        assertEquals(344, LinuxHiDpiScale.parseEdidWidthMm(edid))

        // Corrupt header -> null
        edid[0] = 0x01
        assertNull(LinuxHiDpiScale.parseEdidWidthMm(edid))
        assertNull(LinuxHiDpiScale.parseEdidWidthMm(ByteArray(32)))
    }
}
