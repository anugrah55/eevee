package io.github.anugrah55.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GridTest {
    private fun cells(rows: Int, columns: Int, w: Int = 134, h: Int = 90) =
        (0 until rows * columns).map { i -> Box(70 + i % columns * w, 1532 + i / columns * h, 70 + (i % columns + 1) * w, 1532 + (i / columns + 1) * h) }

    @Test fun `a month is a grid`() {
        assertTrue(Grid.isGrid(cells(5, 7)))
        assertTrue("the last week can be short", Grid.isGrid(cells(5, 7).dropLast(4)))
    }

    @Test fun `a keypad read column by column is put into rows`() {
        val pad = cells(4, 4)
        val byColumn = (0 until 4).flatMap { c -> (0 until 4).map { r -> pad[r * 4 + c] } }
        assertEquals(pad, Grid.inReadingOrder(byColumn, { true }) { it })
    }

    @Test fun `captions of a row are not a grid`() {
        assertFalse("too few", Grid.isGrid(cells(1, 3)))
        assertFalse("one long line of texts", Grid.isGrid(cells(1, 12)))
        assertFalse("a stack of lines", Grid.isGrid(cells(12, 1)))
        assertFalse("mixed sizes", Grid.isGrid((1..12).map { Box(0, it * 50, it * 40, it * 50 + 20 + it * 5) }))
    }
}
