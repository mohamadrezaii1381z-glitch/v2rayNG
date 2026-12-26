package com.v2ray.ang

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class BrandingTest {

    private val oldNames = Regex("v2ray ?ng|f-droid", RegexOption.IGNORE_CASE)

    @Test
    fun `launcher shortcuts open this app`() {
        val file = when (BuildConfig.FLAVOR) {
            "direct" -> "src/direct/res/xml/shortcuts.xml"
            else -> "src/main/res/xml/shortcuts.xml"
        }
        val targets = Regex("targetPackage=\"([^\"]+)\"").findAll(File(file).readText()).map { it.groupValues[1] }.toList()
        assertTrue(targets.isNotEmpty())
        assertEquals(setOf(BuildConfig.APPLICATION_ID), targets.toSet())
    }

    @Test
    fun `only the about page names the original project`() {
        val texts = File("src").walk()
            .filter { it.extension == "xml" && it.parentFile.name.startsWith("values") && it.name != "strings_about.xml" }
            .toList()
        assertTrue(texts.isNotEmpty())
        assertEquals(emptyList<File>(), texts.filter { oldNames.containsMatchIn(it.readText()) })
    }
}
