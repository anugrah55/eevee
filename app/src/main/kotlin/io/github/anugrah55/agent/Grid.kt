package io.github.anugrah55.agent

import kotlin.math.abs

/** Tells a grid of separate targets from a row that is merely described by a few texts. */
object Grid {
    fun isGrid(cells: List<Box>): Boolean {
        if (cells.size < 8) return false
        val w = cells.map { it.width }.sorted()[cells.size / 2]
        val h = cells.map { it.height }.sorted()[cells.size / 2]
        val same = cells.filter { abs(it.width - w) <= 3 && abs(it.height - h) <= 3 }
        // At least two rows and three columns, and nearly every cell has the same size.
        return same.size * 10 >= cells.size * 9 && same.distinctBy { it.top }.size >= 2 && same.distinctBy { it.left }.size >= 3
    }
}
