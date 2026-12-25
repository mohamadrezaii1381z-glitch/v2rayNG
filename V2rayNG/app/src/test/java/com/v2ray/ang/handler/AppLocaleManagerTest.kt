package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AppLocaleManagerTest {

    @Test
    fun persianAndEnglishPhonesAreFollowed() {
        assertEquals("", AppLocaleManager.overrideTag("fa"))
        assertEquals("", AppLocaleManager.overrideTag("en"))
    }

    @Test
    fun everyOtherPhoneGetsEnglish() {
        // Includes the languages that earlier versions were translated into.
        listOf("ar", "az", "bn", "bqi", "ru", "vi", "zh", "de", "ku", null).forEach {
            assertEquals("en", AppLocaleManager.overrideTag(it), "phone language: $it")
        }
    }
}
