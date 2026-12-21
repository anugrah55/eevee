package io.github.anugrah55.agent

import kotlin.math.abs

/** Tells a grid of separate targets from a row that is merely described by a few texts. */
object Grid {
    /** Keypads often come column by column. Models expect rows, and guess wrong numbers otherwise. */
    fun <T> inReadingOrder(all: List<T>, isButton: (T) -> Boolean, box: (T) -> Box): List<T> {
        val buttons = all.indices.filter { isButton(all[it]) }
        if (buttons.size < 8) return all
        val w = buttons.map { box(all[it]).width }.sorted()[buttons.size / 2]
        val h = buttons.map { box(all[it]).height }.sorted()[buttons.size / 2]
        val pad = buttons.filter { abs(box(all[it]).width - w) <= 3 && abs(box(all[it]).height - h) <= 3 }
        if (!isGrid(pad.map { box(all[it]) })) return all
        val rows = ArrayList<ArrayList<T>>()
        for (b in pad.map { all[it] }.sortedBy { box(it).top }) {
            if (rows.isEmpty() || box(b).top - box(rows.last()[0]).top > h / 2) rows += arrayListOf(b) else rows.last() += b
        }
        val sorted = rows.flatMap { row -> row.sortedBy { box(it).left } }
        return all.toMutableList().also { out -> pad.forEachIndexed { i, slot -> out[slot] = sorted[i] } }
    }

    fun isGrid(cells: List<Box>): Boolean {
        if (cells.size < 8) return false
        val w = cells.map { it.width }.sorted()[cells.size / 2]
        val h = cells.map { it.height }.sorted()[cells.size / 2]
        val same = cells.filter { abs(it.width - w) <= 3 && abs(it.height - h) <= 3 }
        // At least two rows and three columns, and nearly every cell has the same size.
        return same.size * 10 >= cells.size * 9 && same.distinctBy { it.top }.size >= 2 && same.distinctBy { it.left }.size >= 3
    }
}
