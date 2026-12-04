package net.seilent.funeplayer.launcher.ui

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.Word
import net.seilent.funekit.kit.lookOf
import net.seilent.funekit.scale
import net.seilent.funeplayer.launcher.AppEntry
import net.seilent.funeplayer.launcher.AppRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerLookTest {
    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(720, 1280, 35, none, none, none, none, none), Nav.None, Surface.Page)

    private fun row(label: String, letter: Int) = AppRow(AppEntry("p.$label", "p.$label.Main", 0, label, 1, 100), letter)

    private fun rowsOf(vararg labels: String) = drawerRows(labels.map { row(it, it[0] - 'A' + 1) })

    private val many = rowsOf(*Array(30) { "${'A' + it / 4}${'a' + it % 4}" })

    private fun drawer(rows: List<DrawerRow>) = Drawer(s, Chrome(s, Word.none, emptyList()), DrawerState().also { it.reset(rows) })

    private fun looks(d: Drawer, rows: List<DrawerRow>, t: Long): List<RowLook> {
        d.press.look(t)
        return rows.indices.map { d.look(it, rows[it].app != null, t) }
    }

    private fun changed(a: List<RowLook>, b: List<RowLook>): Set<Int> = a.indices.filter { a[it] != b[it] }.toSet()

    @Test
    fun atRestEveryRowLooksTheSameAcrossAHundredFrames() {
        val d = drawer(many)
        val first = looks(d, many, 1000L)
        for (k in 1..100) assertEquals(first, looks(d, many, 1000L + k * 16L))
    }

    @Test
    fun aFlingChangesOnlyTheRowsTheFocusLeavesAndReaches() {
        val d = drawer(many)
        var t = 1000L
        var prev = looks(d, many, t)
        var moved = 0
        for (k in 1..40) {
            t += 16L
            val from = d.focus.row
            val off = k * 40
            d.afterScroll(many, off, t)
            val to = d.focus.row
            val now = looks(d, many, t)
            val diff = changed(prev, now)
            if (from == to) assertEquals(emptySet<Int>(), diff) else assertEquals(setOf(from, to), diff)
            if (from != to) moved++
            prev = now
        }
        assertTrue("focus moved $moved times", moved > 0)
    }

    @Test
    fun aPressOnTheFocusedRowChangesOnlyThatRow() {
        val d = drawer(many)
        val i = d.focus.row
        val rest = looks(d, many, 1000L)
        d.down(i, many.size, true, 1000L)
        d.tap(1050L)
        var seen = false
        for (k in 0..40) {
            val now = looks(d, many, 1000L + k * 16L)
            val diff = changed(rest, now)
            assertTrue("rows $diff", diff.isEmpty() || diff == setOf(i))
            if (diff == setOf(i)) seen = true
        }
        assertTrue(seen)
    }

    @Test
    fun aGlowChangesOnlyItsRow() {
        val d = drawer(many)
        val rest = looks(d, many, 1000L)
        d.glow.arm(5, 1000L)
        for (k in 0..((Tok.motion_pressGlow / 16).toInt() + 2)) {
            val diff = changed(rest, looks(d, many, 1000L + k * 16L))
            assertEquals(setOf(5), diff)
        }
    }

    @Test
    fun aRefocusWithNoFrameWriteChangesTheLooksOfItsTwoRowsOnly() {
        val old = rowsOf("Aa", "Ab", "Ba", "Bb", "Bc", "Ca", "Cb")
        val next = rowsOf("Aa", "Ab", "Ac", "Ba", "Bb", "Bc", "Ca", "Cb")
        val d = drawer(old)
        d.focus.set(5, old.size, 0L, false)
        val frame = mutableLongStateOf(1000L)
        val covered = mutableStateOf(false)
        Snapshot.sendApplyNotifications()
        val states = next.indices.map { i -> lookOf(covered) { d.look(i, next[i].app != null, frame.longValue) } }
        val before = states.map { it.value }
        d.st.refocus(next, frame.longValue)
        val after = states.map { it.value }
        assertEquals(6, d.focus.row)
        assertEquals(setOf(5, 6), changed(before, after))
    }

    @Test
    fun aDrawerRebuiltOverTheSameStateGivesTheSameLooks() {
        val st = DrawerState().also { it.reset(many) }
        val a = Drawer(s, Chrome(s, Word.none, emptyList()), st)
        val b = Drawer(s, Chrome(s, Word.none, emptyList()), st)
        assertEquals(looks(a, many, 1000L), looks(b, many, 1000L))
    }

    @Test
    fun aPressOnARowScrolledOutOfTheDrawerKeepsNoFrame() {
        val d = drawer(many)
        val i = d.focus.row
        d.press.down(i, PRESS_AT)
        val far = (many.size - 1) * d.geo.pitch
        assertTrue("premise: the press still moves", d.press.stale(PRESS_AT + PRESS_STEP))
        assertFalse(d.animating(PRESS_AT + PRESS_STEP, far))
        assertTrue(d.animating(PRESS_AT + PRESS_STEP, 0))
    }

    companion object {
        private const val PRESS_AT = 10_000L
        private const val PRESS_STEP = 10L
    }
}
