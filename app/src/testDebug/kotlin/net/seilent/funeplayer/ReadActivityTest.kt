package net.seilent.funeplayer

import android.content.Intent
import android.os.Looper
import androidx.window.testing.layout.TestWindowLayoutInfo
import androidx.window.testing.layout.WindowLayoutInfoPublisherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import net.seilent.funekit.api.Listing
import net.seilent.funeplayer.client.FuneClient
import net.seilent.funeplayer.client.connect
import net.seilent.funeplayer.client.startCold
import net.seilent.funeplayer.client.startPlayer
import net.seilent.funekit.fake.FakeSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.util.zip.CRC32

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadActivityTest {
    @get:Rule
    val publisher = WindowLayoutInfoPublisherRule()

    private fun read(mode: String): ReadActivity {
        val c = Robolectric.buildActivity(ReadActivity::class.java, Intent().putExtra(READ, mode)).setup()
        repeat(SPINS) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(STEP_MS)) }
        return c.get()
    }

    private fun lines(tag: String) = ShadowLog.getLogsForTag(tag).map { it.msg }

    @Test
    fun theScaleModeLogsTheDensityAndBaseLinesAndFinishes() {
        val a = read("scale")
        val l = lines(READ_TAG)
        assertEquals(l.toString(), SCALE_LINES, l.size)
        assertTrue(l[0], l[0].startsWith("xdpi "))
        assertTrue(l[3], l[3].startsWith("fit "))
        assertTrue(l[4], l[4].startsWith("page "))
        assertTrue(a.isFinishing)
    }

    @Test
    fun theIdleModeLogsTheLaunchersClockAndFinishes() {
        val clock = (RuntimeEnvironment.getApplication() as FuneApp).idle
        clock.resumed(true, LAST_MS)
        val a = read("idle")
        val l = lines(READ_TAG)
        assertEquals(l.toString(), 1, l.size)
        assertTrue(l[0], l[0].startsWith("idle: uptime "))
        assertTrue(l[0], l[0].endsWith(" last $LAST_MS returned none gap none"))
        assertTrue(a.isFinishing)
    }

    @Test
    fun thePostureModeLogsTheFirstLayoutAndFinishes() {
        val c = Robolectric.buildActivity(ReadActivity::class.java, Intent().putExtra(READ, "posture")).setup()
        publisher.overrideWindowLayoutInfo(TestWindowLayoutInfo(emptyList()))
        repeat(SPINS) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(STEP_MS)) }
        assertEquals(listOf("posture: flat"), lines(READ_TAG))
        assertTrue(c.get().isFinishing)
    }

    @Test
    fun theClientModeReadsPagesJumpsTheLargestPageAndArtWithTheProviderBytes() = runTest {
        val side = startPlayer(FakeSet.Demo, 1)
        val rig = connect(side)
        val out = mutableListOf<String>()
        readClient(rig.client.library, ART_SIDE, { out += it })
        assertEquals(READ_PAGES, out.count { it.startsWith("page ") && it.endsWith("asked=$PAGE_COUNT read=$PAGE_COUNT") })
        val g = rig.client.library.generation.value
        val letters = rig.client.library.view(g).sections(Listing.Songs).map { it.toInt() }.distinct().size
        assertEquals(letters, out.count { it.startsWith("jump ") })
        assertEquals(1, out.count { it.startsWith("largest ") && it.endsWith("asked=${FuneClient.PAGE_ROWS} read=${FuneClient.PAGE_ROWS}") })
        val arts = out.filter { it.startsWith("art ") }
        assertTrue(arts.toString(), arts.size in 1..READ_ARTS)
        val view = side.fake.library.view()
        val rows = view.page(Listing.Songs, 0, PAGE_COUNT).rows.associateBy { it.id }
        for (a in arts) {
            val f = a.split(' ').associate { it.substringBefore('=') to it.substringAfter('=') }
            val r = rows[f.getValue("track").toLong()] ?: continue
            val b = requireNotNull(view.art(requireNotNull(r.art), ART_SIDE))
            assertEquals(a, CRC32().apply { update(b) }.value.toString(), f.getValue("crc"))
        }
    }

    @Test
    fun theClientModeGivesUpAtItsWaitWhenNoStartTurnsReady() = runTest {
        val side = startCold(FakeSet.Huge, 1)
        val rig = connect(side)
        val out = mutableListOf<String>()
        readClient(rig.client.library, ART_SIDE, { out += it })
        assertEquals(listOf("client timeout"), out)
        assertTrue(testScheduler.currentTime >= CLIENT_WAIT_MS)
    }

    private companion object {
        const val SPINS = 200
        const val STEP_MS = 16L
        const val SCALE_LINES = 5
        const val LAST_MS = 1_000L
        const val ART_SIDE = 48
    }
}
