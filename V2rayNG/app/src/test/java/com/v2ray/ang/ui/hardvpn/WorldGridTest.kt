package com.v2ray.ang.ui.hardvpn

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs

class WorldGridTest {

    private val grid = WorldGrid.parse(File("src/main/res/raw/hardvpn_world.bin").inputStream())

    private fun dots(code: String?): List<Triple<Float, Float, Boolean>> = buildList {
        val centre = grid.centreOf(code) ?: WorldGrid.DefaultCentre
        grid.forEachDot(centre, code, 30f, 45f, 40f) { dx, dy, own -> add(Triple(dx, dy, own)) }
    }

    @Test
    fun everyCountryWithAFlagHasAPlaceOnTheMap() {
        val codes = File("src/main/res/drawable-nodpi").list().orEmpty()
            .filter { it.startsWith("flag_") }.map { it.substring(5, 7) }
        assertTrue(codes.isNotEmpty())
        codes.forEach { assertNotNull(grid.centreOf(it), it) }
    }

    @Test
    fun countryDotsSurroundItsCentre() {
        val own = dots("de").filter { it.third }
        assertTrue(own.size > 10)
        assertTrue(own.all { abs(it.first) < 6f && abs(it.second) < 6f })
    }

    @Test
    fun dotsStayInsideTheRequestedArea() {
        dots("FR").forEach { (dx, dy, _) ->
            assertTrue(dx in -30f..30f && dy in -45f..40f)
        }
    }

    @Test
    fun mapContinuesAcrossTheDateLine() {
        val newZealand = grid.centreOf("NZ")!!
        var america = 0
        grid.forEachDot(newZealand, "US", 100f, 120f, 40f) { dx, _, own -> if (own && dx > 0) america++ }
        assertTrue(america > 100)
    }

    @Test
    fun unknownCountryHasNoPlaceAndNoHighlight() {
        assertNull(grid.centreOf(null))
        assertNull(grid.centreOf("ZZ"))
        assertEquals(0, dots(null).count { it.third })
        assertTrue(dots(null).size > 500)
    }
}
