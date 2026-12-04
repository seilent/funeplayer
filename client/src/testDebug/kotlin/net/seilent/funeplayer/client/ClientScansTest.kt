package net.seilent.funeplayer.client

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import net.seilent.funekit.api.Refused
import net.seilent.funekit.api.ScanProgress
import net.seilent.funekit.fake.FakeSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClientScansTest {
    @Test
    fun aRescanAndARebuildAnswerTheNumbersThePlayerAsked() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val c = connect(side).client
        val n = c.scans.rescan()
        assertEquals(n, withTimeout(WAIT_MS) { c.library.scan.first { it.asked == n } }.asked)
        assertEquals(n + 1, c.scans.rebuild())
        assertEquals(n + 2, c.scans.rescan())
    }

    @Test
    fun aRefusedRebuildThrowsRefused() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val c = connect(side).client
        side.native.rebuildRefusal = NOT_PRESENT
        val e = runCatching { c.scans.rebuild() }.exceptionOrNull()
        assertTrue("$e", e is Refused && e.text == NOT_PRESENT)
    }

    @Test
    fun theLinkMovesAtARebindOnceTheNewPlayersScanStateLanded() = runTest {
        val one = startPlayer(FakeSet.Main, 1)
        val rig = connect(one)
        val c = rig.client
        val first = c.scans.link.value
        assertTrue("bound: $first", first != 0L)
        val n = c.scans.rescan()
        c.scans.rescan()
        withTimeout(WAIT_MS) { c.library.scan.first { it.asked == n + 1 } }
        one.die()
        assertEquals(0L, c.scans.link.value)
        val two = startPlayer(FakeSet.Main, 2)
        val moves = mutableListOf<Pair<Long, ScanProgress>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { c.scans.link.collect { moves += it to c.library.scan.value } }
        connect(rig, two)
        val (moved, read) = moves.last()
        assertTrue("$moves", moved > first)
        assertEquals("the scan state read at the move is the new player's", two.fake.library.scan.value.asked, read.asked)
    }

    private companion object {
        const val WAIT_MS = 60_000L
        const val NOT_PRESENT = "folder not present"
    }
}
