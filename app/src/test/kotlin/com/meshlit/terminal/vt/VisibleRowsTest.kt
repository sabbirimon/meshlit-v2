package com.meshlit.terminal.vt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The renderer draws [Screen.visibleRows], so the scrollback has to
 * be reachable. Before this existed, the grid renderer could only
 * reach the active page, and every line that scrolled off the
 * bottom became invisible — which is most of what a user wants to
 * read back.
 */
class VisibleRowsTest {

    @Test fun anEmptyScreenHasExactlyOnePageOfRows() {
        val screen = Screen(cols = 80, rows = 24)
        assertEquals(24, screen.visibleRows().size)
    }

    @Test fun scrolledLinesStayVisibleInOrder() {
        val screen = Screen(cols = 20, rows = 4, maxScrollback = 100)
        // Six lines on a four-row page: the first two scroll off the
        // top into the scrollback and must still be readable.
        (1..6).forEach { screen.process("line$it\r\n") }
        val text = screen.visibleRows().map { textOf(it) }
        assertEquals(
            "every line, in order, oldest first",
            listOf("line1", "line2", "line3", "", "line4", "line5", "line6", ""),
            text,
        )
    }

    @Test fun theActivePageIsTheTailOfTheVisibleRows() {
        val screen = Screen(cols = 20, rows = 4, maxScrollback = 100)
        (1..6).forEach { screen.process("line$it\r\n") }
        val rows = screen.visibleRows()
        // The last `screen.rows` entries are the active page.
        assertEquals(4, rows.takeLast(4).size)
        assertEquals("line4", textOf(rows[rows.size - 4]))
        assertEquals("line6", textOf(rows[rows.size - 2]))
    }

    @Test fun aShortOutputFillsOnlyTheActivePage() {
        val screen = Screen(cols = 20, rows = 4, maxScrollback = 100)
        screen.process("one\r\ntwo\r\n")
        val text = screen.visibleRows().map { textOf(it) }
        assertEquals(listOf("one", "two", "", ""), text)
    }

    @Test fun clearingDropsTheScrollbackToo() {
        val screen = Screen(cols = 20, rows = 4, maxScrollback = 100)
        (1..6).forEach { screen.process("line$it\r\n") }
        assertTrue(screen.visibleRows().size > screen.rows)
        screen.reset()
        assertEquals(screen.rows, screen.visibleRows().size)
    }

    /** The visible text of a row, with the trailing blanks removed. */
    private fun textOf(row: Row): String {
        val text = StringBuilder()
        for (col in row.cells.indices) {
            val cell = row[col]
            if (cell.codepoint == 0) continue
            text.append(Character.toChars(cell.codepoint))
        }
        return text.toString().trimEnd()
    }
}
