package net.seilent.funeplayer.launcher.ui

import net.seilent.funeplayer.launcher.AppEntry
import net.seilent.funeplayer.launcher.AppRow
import org.junit.Assert.assertEquals
import org.junit.Test

class DrawerFocusTest {
    private fun row(label: String, letter: Int, user: Long = 0) = AppRow(AppEntry("p.$label", "p.$label.Main", user, label, 1, 100), letter)

    private fun rowsOf(vararg labels: String) = drawerRows(labels.map { row(it, it[0] - 'A' + 1) })

    private val rows = drawerRows(listOf(row("Aa", 1), row("Ab", 1), row("Ba", 2), row("Bb", 2), row("Bc", 2), row("Ca", 3), row("Cb", 3)))

    @Test
    fun theRowsAreDividersAtZeroThreeAndSeven() {
        assertEquals(listOf(0, 3, 7), rows.indices.filter { rows[it].app == null })
    }

    @Test
    fun theFirstAppRowFromAnIndexSkipsItsDivider() {
        assertEquals(1, drawerApp(rows, 0))
        assertEquals(4, drawerApp(rows, 3))
        assertEquals(8, drawerApp(rows, 7))
        assertEquals(5, drawerApp(rows, 5))
        assertEquals(0, drawerApp(emptyList(), 0))
    }

    @Test
    fun aFocusStillWhollyInViewOrMovedOntoAnAppRowIsTheKitsAnswer() {
        assertEquals(4, drawerFocus(rows, 4, 30, 40, 10))
        assertEquals(2, drawerFocus(rows, 1, 15, 40, 10))
    }

    @Test
    fun aFirstWholeRowThatIsADividerMovesForwardToTheNextAppRowInView() {
        assertEquals(4, drawerFocus(rows, 1, 30, 40, 10))
        assertEquals(8, drawerFocus(rows, 2, 70, 30, 10))
    }

    @Test
    fun aLastWholeRowThatIsADividerMovesBackwardToThePreviousAppRowInView() {
        assertEquals(6, drawerFocus(rows, 9, 40, 40, 10))
        assertEquals(2, drawerFocus(rows, 6, 0, 40, 10))
    }

    @Test
    fun withNoAppRowWhollyInViewPastTheDividerTheFocusStays() {
        assertEquals(1, drawerFocus(rows, 1, 30, 15, 10))
        assertEquals(9, drawerFocus(rows, 9, 65, 15, 10))
    }

    @Test
    fun anInstallBeforeTheFocusedAppKeepsTheFocusOnThatApp() {
        val next = rowsOf("Aa", "Ab", "Ac", "Ba", "Bb", "Bc", "Ca", "Cb")
        assertEquals(6, drawerRefocus(rows, next, 5))
        assertEquals("Bb", next[6].app?.label)
    }

    @Test
    fun removingTheFocusedAppFocusesTheAppRowNowAtItsIndex() {
        val next = rowsOf("Aa", "Ab", "Ba", "Bc", "Ca", "Cb")
        assertEquals(5, drawerRefocus(rows, next, 5))
        assertEquals("Bc", next[5].app?.label)
    }

    @Test
    fun removingALettersLastAppFocusesTheNextLettersFirstApp() {
        val old = rowsOf("Aa", "Ab", "Ba", "Ca", "Cb")
        val next = rowsOf("Aa", "Ab", "Ca", "Cb")
        assertEquals(listOf(0, 3, 5), old.indices.filter { old[it].app == null })
        assertEquals(listOf(0, 3), next.indices.filter { next[it].app == null })
        assertEquals(4, drawerRefocus(old, next, 4))
        assertEquals("Ca", next[4].app?.label)
    }

    @Test
    fun removingTheLastAppWithNoAppRowAfterItFocusesTheFirstAppRow() {
        assertEquals(1, drawerRefocus(rowsOf("Aa", "Ca"), rowsOf("Aa"), 3))
    }

    @Test
    fun theFocusedAppIsFoundByUserAndPackage() {
        val old = drawerRows(listOf(row("Ma", 13), row("Ma", 13, 10)))
        val next = drawerRows(listOf(row("Ab", 1), row("Ma", 13), row("Ma", 13, 10)))
        assertEquals(4, drawerRefocus(old, next, 2))
        assertEquals(10L, next[4].app?.user)
    }

    @Test
    fun emptyRowsFilledFocusTheFirstAppRowAndEmptiedRowsFocusRowZero() {
        assertEquals(1, drawerRefocus(emptyList(), rows, 0))
        assertEquals(0, drawerRefocus(rows, emptyList(), 5))
    }

    @Test
    fun noRowsKeepTheFocus() {
        assertEquals(0, drawerFocus(emptyList(), 0, 30, 40, 10))
    }
}
