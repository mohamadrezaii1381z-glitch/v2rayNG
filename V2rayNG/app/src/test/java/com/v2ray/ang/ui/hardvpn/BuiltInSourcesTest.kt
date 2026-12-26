package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.isListOverdue
import com.v2ray.ang.ui.hardvpn.data.parseBuiltInSources
import com.v2ray.ang.ui.hardvpn.data.renumberedServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BuiltInSourcesTest {

    @Test
    fun listsGoToTheirOwnSectionWithAStableId() {
        val parsed = parseBuiltInSources(
            "home.1\tHardVPN\thttps://a.example/s https://b.example/s\n" +
                    "explore.2\tمردمی\thttps://a.example/e\n" +
                    "openvpn.1\tOpenVPN\thttps://a.example/o https://b.example/o"
        )
        assertEquals(listOf("hardvpn_builtin_home_1", "hardvpn_builtin_explore_2"), parsed.xray.map { it.id })
        assertEquals(listOf(ConfigDomain.Home, ConfigDomain.Explore), parsed.xray.map { it.domain })
        assertEquals(listOf("https://a.example/s", "https://b.example/s"), parsed.xray.first().urls)
        assertEquals("مردمی", parsed.xray[1].name)
        assertEquals(listOf("https://a.example/o", "https://b.example/o"), parsed.openVpn.single().urls)
    }

    @Test
    fun missingFileAndPlainHttpGiveNoSource() {
        assertTrue(parseBuiltInSources("").xray.isEmpty())
        assertTrue(parseBuiltInSources("home.1\tHardVPN\thttp://a.example/s").xray.isEmpty())
    }

    @Test
    fun severalListsPerSectionAreKept() {
        val parsed = parseBuiltInSources(
            (1..3).joinToString("\n") { "home.$it\tH$it\thttps://a.example/h$it\nopenvpn.$it\tO$it\thttps://a.example/o$it" }
        )
        assertEquals(3, parsed.xray.map { it.id }.distinct().size)
        assertEquals(3, parsed.openVpn.map { it.id }.distinct().size)
    }

    @Test
    fun listsAreDownloadedAgainAfterAboutADay() {
        val now = 1_000_000_000_000L
        val hour = 3_600_000L
        assertFalse(isListOverdue(now - hour, now, serverCount = 5))
        assertTrue(isListOverdue(now - 24 * hour, now, serverCount = 5))
        assertTrue(isListOverdue(now - hour, now, serverCount = 0))
        assertTrue(isListOverdue(-1L, now, serverCount = 5))
        assertTrue(isListOverdue(now + 48 * hour, now, serverCount = 5))
    }

    @Test
    fun aSelectionFollowsItsServerToTheNewId() {
        fun server(id: String, name: String, ping: Long? = null) =
            SafeServer(id, name, "", null, ping, ConfigDomain.Home, "s", "Main")

        val servers = listOf(server("n1", "Germany", 90), server("n2", "Germany", 40), server("n3", "France"))
        assertEquals("n2", renumberedServer("old", "Germany", servers)?.guid)
        assertNull(renumberedServer("n1", "Germany", servers))
        assertNull(renumberedServer("old", "Japan", servers))
        assertNull(renumberedServer("old", null, servers))
    }
}
