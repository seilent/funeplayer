package net.seilent.funeplayer.launcher.ui

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import net.seilent.funekit.Roles
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.home.HomeMenu
import net.seilent.funekit.kit.lookOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeLookTest {
    private val keys = homeKeys(false)

    private val entered: Long = ((keys.size - 1) * Tok.motion_homeEnterStagger + maxOf(Tok.motion_homeEnter, Tok.motion_homeEnterPeek)).toLong()

    @Test
    fun theRestIsEqualAcrossFramesAtRestAndAfterTheEnter() {
        val m = HomeMenu(keys.size)
        val first = m.restAt(1000L, false)
        for (k in 1..100) assertEquals(first, m.restAt(1000L + k * 16L, false))
        m.enter(2000L)
        assertNotEquals(first, m.restAt(2000L, false))
        val done = m.restAt(2000L + entered, false)
        for (k in 1..100) assertEquals(done, m.restAt(2000L + entered + k * 16L, false))
        assertEquals(first, done)
    }

    @Test
    fun aPressOnTheFocusedItemChangesOnlyThatItem() {
        val m = HomeMenu(keys.size)
        val i = m.focus.row
        val rest = m.restAt(1000L, false)
        m.down(i, 1000L)
        m.tap(1050L)
        var seen = false
        for (k in 0..40) {
            val now = m.restAt(1000L + k * 16L, false)
            assertEquals(rest.ring, now.ring, 0f)
            assertEquals(rest.ringLit, now.ringLit, 0f)
            for (j in keys.indices) if (j != i) assertEquals(rest.items[j], now.items[j])
            if (now.items[i] != rest.items[i]) seen = true
        }
        assertTrue(seen)
    }

    @Test
    fun aRingLitFlipWithNoFrameWriteChangesTheRingOfTheLookAlone() {
        val m = HomeMenu(keys.size)
        val frame = mutableLongStateOf(1000L)
        val lit = mutableStateOf(false)
        val covered = mutableStateOf(false)
        Snapshot.sendApplyNotifications()
        val look = lookOf(covered) { m.restAt(frame.longValue, lit.value) }
        val off = look.value
        lit.value = true
        val on = look.value
        assertEquals(Tok.alpha_mid, off.ring, 0f)
        assertEquals(Tok.alpha_full, on.ring, 0f)
        assertEquals(off.items, on.items)
        assertEquals(off.ringLit, on.ringLit, 0f)
    }

    @Test
    fun anEnterWithNoFrameWriteChangesTheRestAndThePeek() {
        val m = HomeMenu(keys.size)
        val frame = mutableLongStateOf(1000L)
        val covered = mutableStateOf(false)
        Snapshot.sendApplyNotifications()
        val look = lookOf(covered) { m.restAt(frame.longValue, false) }
        val peek = lookOf(covered) { m.peek(frame.longValue) }
        val before = look.value
        assertEquals(1f, peek.value, 0f)
        m.enter(frame.longValue)
        assertNotEquals(before, look.value)
        assertEquals(m.restAt(frame.longValue, false), look.value)
        assertTrue(peek.value < 1f)
        assertEquals(m.peek(frame.longValue), peek.value, 0f)
    }

    @Test
    fun theFocusPartIsTheBareRowAlphaThatAMoveLookMultiplies() {
        val m = HomeMenu(keys.size)
        m.down(2, 1000L)
        val r = m.restAt(1100L, false)
        for (j in keys.indices) assertEquals(m.focus.rowAlpha(j, 1100L, Roles.homeItem.alpha, Tok.type_homeItem_alphaDim), r.items[j].focus, 0f)
        assertEquals(Tok.alpha_full, r.items[2].alpha, 0f)
    }
}
