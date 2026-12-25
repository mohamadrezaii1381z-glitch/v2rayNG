package com.v2ray.ang.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrafficStatsConfigTest {

    private fun enabled(text: String): JsonObject =
        JsonParser.parseString(text).asJsonObject.also { CoreConfigManager.enableTrafficStats(it) }

    private fun assertCounts(config: JsonObject) {
        assertTrue(config.get("stats").isJsonObject)
        val system = config.getAsJsonObject("policy").getAsJsonObject("system")
        assertTrue(system.get("statsOutboundUplink").asBoolean)
        assertTrue(system.get("statsOutboundDownlink").asBoolean)
    }

    @Test
    fun aConfigWithoutStatisticsGetsThem() = assertCounts(enabled("{}"))

    @Test
    fun theUsersOwnPolicyIsKept() {
        val config = enabled(
            """{"policy":{"levels":{"0":{"connIdle":120}},"system":{"statsInboundUplink":true,"statsOutboundUplink":false}}}"""
        )
        assertCounts(config)
        val policy = config.getAsJsonObject("policy")
        assertEquals(120, policy.getAsJsonObject("levels").getAsJsonObject("0").get("connIdle").asInt)
        assertTrue(policy.getAsJsonObject("system").get("statsInboundUplink").asBoolean)
    }
}
