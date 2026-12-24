package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.donationUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DonatedServersTest {

    @Test
    fun an_unset_or_insecure_address_switches_the_feature_off() {
        listOf("", "  ", "https://", "http://donate.example.org", "donate.example.org").forEach {
            assertNull(donationUrl(it, "/feed/xray"), it)
        }
    }

    @Test
    fun paths_are_joined_with_one_slash() {
        assertEquals("https://donate.example.org/feed/xray", donationUrl("https://donate.example.org/", "/feed/xray"))
        assertEquals("https://donate.example.org/", donationUrl(" https://donate.example.org ", "/"))
    }

    @Test
    fun names_given_by_the_donation_site_are_recognised_as_countries() {
        assertEquals("DE", detectCountryCode("Germany 12"))
        assertEquals("TR", detectCountryCode("Türkiye 3"))
        assertEquals("HK", detectCountryCode("Hong Kong SAR China 5"))
        assertNull(detectCountryCode("Server 7"))
    }
}
