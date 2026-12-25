package com.v2ray.ang.ui.hardvpn

import java.io.DataInputStream
import java.io.InputStream
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/** Height of one row of the hexagonal dot grid, in columns. */
const val GRID_ROW_HEIGHT = 0.87f

/** A point on the grid: [x] in columns from the date line, [y] in rows from the top. */
class GridPoint(val x: Float, val y: Float)

/**
 * The whole world as a small grid of land dots (Mercator, 80°N to 56°S), generated from the
 * public-domain Natural Earth map. Each cell holds 0 for sea or the number of its country.
 *
 * File layout of `raw/hardvpn_world.bin`, big endian: columns, rows (u16), country count (u8);
 * per country two ASCII letters and its centre x, y (u16, hundredths of a cell); then the cells.
 */
class WorldGrid private constructor(
    private val columns: Int,
    private val rows: Int,
    private val cells: ByteArray,
    private val places: Map<String, Place>,
) {
    private class Place(val index: Int, val centre: GridPoint)

    /** Centre of a country, or null when the code is unknown. */
    fun centreOf(countryCode: String?): GridPoint? = place(countryCode)?.centre

    private fun place(countryCode: String?) = countryCode?.let { places[it.uppercase(Locale.ROOT)] }

    /**
     * Visits every land dot within the given distances of [centre]. The offsets passed to
     * [visit] are in columns on both axes, so a caller only multiplies by its dot spacing.
     * The world wraps around, so a map centred on New Zealand still shows America.
     */
    fun forEachDot(
        centre: GridPoint,
        countryCode: String?,
        side: Float,
        above: Float,
        below: Float,
        visit: (dx: Float, dy: Float, ofCountry: Boolean) -> Unit,
    ) {
        val index = place(countryCode)?.index ?: -1
        val firstRow = ceil(centre.y - above / GRID_ROW_HEIGHT).toInt().coerceAtLeast(0)
        val lastRow = floor(centre.y + below / GRID_ROW_HEIGHT).toInt().coerceAtMost(rows - 1)
        for (row in firstRow..lastRow) {
            val shift = if (row % 2 == 0) 0f else 0.5f
            val first = ceil(centre.x - side - shift).toInt()
            val last = floor(centre.x + side - shift).toInt()
            for (column in first..last) {
                val cell = cells[row * columns + column.mod(columns)].toInt() and 0xFF
                if (cell == 0) continue
                visit(column + shift - centre.x, (row - centre.y) * GRID_ROW_HEIGHT, cell == index)
            }
        }
    }

    companion object {
        /** Shown when no country is known: Europe, Africa and the Middle East. */
        val DefaultCentre = GridPoint(x = 182f, y = 94f)

        fun parse(stream: InputStream): WorldGrid = DataInputStream(stream.buffered()).use { input ->
            val columns = input.readUnsignedShort()
            val rows = input.readUnsignedShort()
            val places = HashMap<String, Place>()
            for (index in 1..input.readUnsignedByte()) {
                val code = String(charArrayOf(input.readUnsignedByte().toChar(), input.readUnsignedByte().toChar()))
                val centre = GridPoint(input.readUnsignedShort() / 100f, input.readUnsignedShort() / 100f)
                places[code] = Place(index, centre)
            }
            WorldGrid(columns, rows, ByteArray(columns * rows).also(input::readFully), places)
        }
    }
}
