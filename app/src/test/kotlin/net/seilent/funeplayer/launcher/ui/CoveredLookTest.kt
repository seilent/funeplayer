package net.seilent.funeplayer.launcher.ui

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.Word
import net.seilent.funekit.kit.home.HomeMenu
import net.seilent.funekit.kit.lookOf
import net.seilent.funekit.scale
import net.seilent.funeplayer.launcher.AppEntry
import net.seilent.funeplayer.launcher.AppRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CoveredLookTest {
    private val none = Insets(0, 0, 0, 0)
    private val window = Window(720, 1280, 35, none, none, none, none, none)
    private val page = scale(window, Nav.None, Surface.Page)
    private val rows = drawerRows(listOf("Aa", "Ab", "Ba", "Bb", "Ca").map { AppRow(AppEntry("p.$it", "p.$it.Main", 0, it, 1, 100), it[0] - 'A' + 1) })
    private val frame = mutableLongStateOf(1000L)

    private fun drawer() = Drawer(page, Chrome(page, Word.none, emptyList()), DrawerState().also { it.reset(rows) })

    private fun step() {
        frame.longValue += 16L
        Snapshot.sendApplyNotifications()
    }

    @Test
    fun aCoveredDrawerRowKeepsItsLookWhateverTheFrameFocusOrPressThenTakesTheCurrentOne() {
        val d = drawer()
        val covered = mutableStateOf(false)
        Snapshot.sendApplyNotifications()
        val looks = rows.indices.map { i -> lookOf(covered) { d.look(i, rows[i].app != null, frame.longValue) } }
        val shown = looks.map { it.value }
        covered.value = true
        step()
        d.down(2, rows.size, true, frame.longValue)
        d.focus.set(4, rows.size, frame.longValue, true)
        repeat(10) { step() }
        assertEquals(shown, looks.map { it.value })
        covered.value = false
        Snapshot.sendApplyNotifications()
        val now = rows.indices.map { d.look(it, rows[it].app != null, frame.longValue) }
        assertEquals(now, looks.map { it.value })
        assertNotEquals(shown, now)
    }

    @Test
    fun aCoveredHomeKeepsItsRestThenTakesTheCurrentOne() {
        val m = HomeMenu(homeKeys(false).size)
        val covered = mutableStateOf(false)
        Snapshot.sendApplyNotifications()
        val rest = lookOf(covered) { m.restAt(frame.longValue, false) }
        val shown = rest.value
        covered.value = true
        step()
        m.down(2, frame.longValue)
        repeat(10) { step() }
        assertEquals(shown, rest.value)
        covered.value = false
        Snapshot.sendApplyNotifications()
        assertEquals(m.restAt(frame.longValue, false), rest.value)
        assertNotEquals(shown, rest.value)
    }

    @Test
    fun aLookFirstReadWhileCoveredIsTheCurrentLookThenFreezes() {
        val d = drawer()
        val m = HomeMenu(homeKeys(false).size)
        d.down(2, rows.size, true, frame.longValue)
        m.down(1, frame.longValue)
        val covered = mutableStateOf(true)
        Snapshot.sendApplyNotifications()
        val row = lookOf(covered) { d.look(2, true, frame.longValue) }
        val home = lookOf(covered) { m.restAt(frame.longValue, false) }
        val firstRow = d.look(2, true, frame.longValue)
        val firstHome = m.restAt(frame.longValue, false)
        assertEquals(firstRow, row.value)
        assertEquals(firstHome, home.value)
        repeat(10) { step() }
        assertEquals(firstRow, row.value)
        assertEquals(firstHome, home.value)
    }
}
