package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.LicenseCatalog
import com.v2ray.ang.ui.hardvpn.data.LicenseGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class LicenseCatalogTest {

    private val directory = File("src/main/assets/${LicenseCatalog.DIRECTORY}")
    private val entries = LicenseCatalog.parse(File(directory, LicenseCatalog.INDEX).readText())

    @Test
    fun `every group of the shipped index has entries with unique ids`() {
        assertEquals(LicenseGroup.entries.toSet(), entries.map { it.group }.toSet())
        assertEquals(entries.size, entries.map { it.id }.toSet().size)
        assertTrue(entries.all { it.name.isNotBlank() && it.license.isNotBlank() && it.url.startsWith("https://") })
    }

    @Test
    fun `every entry shows a bundled text and every bundled text is shown`() {
        val shown = entries.flatMap { it.texts }.toSet()
        val bundled = directory.list().orEmpty().toSet() - LicenseCatalog.INDEX
        assertTrue(entries.all { it.texts.isNotEmpty() })
        assertEquals(bundled, shown)
    }

    @Test
    fun `the engines that ship in the app are listed`() {
        val ids = entries.map { it.id }
        assertTrue(ids.containsAll(listOf("v2rayng", "xray", "awg-android", "openvpn", "hev", "geoip", "geosite")))
    }

    @Test
    fun `invalid index entries are dropped`() {
        assertEquals(emptyList<Any>(), LicenseCatalog.parse(""))
        assertEquals(emptyList<Any>(), LicenseCatalog.parse("""[{"id":"x","group":"unknown"},{"group":"base"}]"""))
    }

    @Test
    fun `paragraphs are split at blank lines`() {
        assertEquals(listOf("a\nb", "c"), LicenseCatalog.splitParagraphs("a\nb\r\n \r\n\nc\n\n"))
    }
}
