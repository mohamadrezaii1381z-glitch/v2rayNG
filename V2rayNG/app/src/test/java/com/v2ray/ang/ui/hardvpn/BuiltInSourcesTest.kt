package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.parseBuiltInSources
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BuiltInSourcesTest {

    @Test
    fun listsGoToTheirOwnSectionWithAStableId() {
        val parsed = parseBuiltInSources(
            "home.1\tHardVPN\thttps://a.example/s https://b.example/s\n" +
                    "explore.2\tمردمی\thttps://a.example/e\n" +
                    "openvpn.1\tOpenVPN\thttps://a.example/o"
        )
        assertEquals(listOf("hardvpn_builtin_home_1", "hardvpn_builtin_explore_2"), parsed.xray.map { it.id })
        assertEquals(listOf(ConfigDomain.Home, ConfigDomain.Explore), parsed.xray.map { it.domain })
        assertEquals(listOf("https://a.example/s", "https://b.example/s"), parsed.xray.first().urls)
        assertEquals("مردمی", parsed.xray[1].name)
        assertEquals(listOf("https://a.example/o"), parsed.openVpn.map { it.url })
    }

    @Test
    fun missingFileAndPlainHttpGiveNoSource() {
        assertTrue(parseBuiltInSources("").xray.isEmpty())
        assertTrue(parseBuiltInSources("home.1\tHardVPN\thttp://a.example/s").xray.isEmpty())
    }
}
