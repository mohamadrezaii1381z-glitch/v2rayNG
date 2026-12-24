package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.enums.RoutingType
import com.v2ray.ang.util.JsonUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class RoutingDefaultsTest {

    private fun preset(type: RoutingType): List<RulesetItem> =
        JsonUtil.fromJson(File("src/main/assets/${type.fileName}").readText(), Array<RulesetItem>::class.java)!!.toList()

    @Test
    fun defaultPresetOpensTheThreeCountriesDirectlyAndKeepsGoogleOnTheProxy() {
        val rules = preset(RoutingType.DIRECT_IR_CN_RU)
        val direct = rules.filter { it.outboundTag == AppConfig.TAG_DIRECT }
        assertTrue(direct.flatMap { it.domain.orEmpty() }
            .containsAll(listOf("geosite:category-ir", "geosite:category-ru", AppConfig.GEOSITE_CN, AppConfig.GEOSITE_PRIVATE)))
        assertTrue(direct.flatMap { it.ip.orEmpty() }
            .containsAll(listOf("geoip:ir", "geoip:ru", AppConfig.GEOIP_CN, AppConfig.GEOIP_PRIVATE)))
        // The first matching rule wins, and the country lists contain google.ru and google.cn.
        val google = rules.indexOfFirst { it.domain?.contains("geosite:google") == true }
        assertEquals(AppConfig.TAG_PROXY, rules[google].outboundTag)
        assertTrue(google < rules.indexOfFirst { it.domain?.contains(AppConfig.GEOSITE_CN) == true })
    }

    @Test
    fun formerDefaultReadBackFromStorageCountsAsUntouched() {
        val former = preset(RoutingType.WHITE)
        val stored = JsonUtil.fromJson(JsonUtil.toJson(former), Array<RulesetItem>::class.java)!!.toList()
        assertTrue(RoutingDefaults.isUntouched(stored.map { it.copy(id = "local") }, former))
    }

    @Test
    fun anyEditKeepsTheUsersRules() {
        val former = preset(RoutingType.WHITE)
        assertFalse(RoutingDefaults.isUntouched(former.drop(1), former))
        assertFalse(RoutingDefaults.isUntouched(former.map { it.copy(enabled = false) }, former))
        assertFalse(RoutingDefaults.isUntouched(former.reversed(), former))
        assertFalse(RoutingDefaults.isUntouched(preset(RoutingType.GLOBAL), former))
        assertFalse(RoutingDefaults.isUntouched(former, null))
    }

    @Test
    fun rootModeNeverAsksTheSystemResolver() {
        assertEquals(listOf("localhost"), RoutingDefaults.directDnsServers(emptyList(), rootMode = false))
        assertEquals(listOf(AppConfig.DNS_DIRECT), RoutingDefaults.directDnsServers(listOf("localhost"), rootMode = true))
        assertEquals(listOf("9.9.9.9"), RoutingDefaults.directDnsServers(listOf("9.9.9.9"), rootMode = true))
    }
}
