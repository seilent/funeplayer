package net.seilent.funeplayer.launcher.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.stack.PagePaint
import net.seilent.funekit.kit.stack.Turn
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.scale
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funekit.screens.host.MusicChromes
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.host.MusicEnv
import net.seilent.funekit.screens.host.MusicTypes
import net.seilent.funekit.screens.host.PageThumb
import net.seilent.funekit.screens.host.pageThumbAtSwap
import net.seilent.funekit.screens.host.pageThumbsAtTurn
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.headerWord
import net.seilent.funekit.screens.music.hub.HUB_ARTISTS
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.HubState
import net.seilent.funekit.screens.music.hub.hubThumbAt
import net.seilent.funekit.screens.music.pivots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HubThumbTest {
    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(W, H, SDK, none, none, none, none, none), Nav.None, Surface.Page)
    private val geo = HubGeo(s)
    private val fake = frozenFake(FakeSet.Demo)
    private val st = HubState()
    private val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
    private val density = Density(1f)
    private val measurer = TextMeasurer(fonts, density, LayoutDirection.Ltr)
    private val chrome = chromeOf(measurer, fonts, s, density, MusicPage.Hub.headerWord ?: "", MusicPage.Hub.pivots, null)
    private val env = MusicEnv(s, s, measurer, fonts, density, null, groundBands(s.heightPx, true), Ink.white, true, Arbiter(s), { 0L }, {}, s)
    private val types = MusicTypes(env, { -1 }, MusicChromes(chrome, chrome, chrome, chrome, chrome, chrome, chrome), RuntimeEnvironment.getApplication())

    private fun model(entry: Long): HubModel = HubModel(entry, MusicPage.Hub, st).also {
        it.select(HUB_SONGS)
        runBlocking { it.load(fake.library.view(), HUB_SONGS) }
    }

    private fun paintOf(m: HubModel): PagePaint = requireNotNull(types.side(m))

    private fun thumb(m: HubModel): PageThumb = requireNotNull(types.thumb(m))

    private fun push(m: HubModel, at: Long) =
        pageThumbsAtTurn(Turn(MoveKind.T2, null, Screen.Music(MusicEntry(m.entry, MusicPage.Hub)), false, false, at)) { thumb(m) }

    private fun swap(m: HubModel, at: Long) = pageThumbAtSwap(Screen.Music(MusicEntry(m.entry, MusicPage.Hub)), at) { thumb(m) }

    private fun poked(m: HubModel): Boolean = m.wake.tryReceive().isSuccess

    @Test
    fun aHubReopenedAfterTheFadeDrawsNoThumbInItsMoveAndTheSwapShowsIt() {
        val a = model(0L)
        assertNotNull(hubThumbAt(a, geo, HUB_SONGS, 0))
        push(a, OPEN)
        assertTrue("the turn start wakes the hub", poked(a))
        assertEquals(1f, paintOf(a).thumbFade(OPEN), 0f)
        swap(a, OPEN + SWAP)
        assertTrue("the swap wakes the hub", poked(a))
        assertFalse(poked(a))
        val b = model(1L)
        assertSame(a.fade, b.fade)
        val again = OPEN + SWAP + REOPEN
        push(b, again)
        assertTrue(poked(b))
        assertEquals("a reopen 3000 ms after the last show", 0f, paintOf(b).thumbFade(again), 0f)
        swap(b, again + SWAP)
        assertTrue("the swap wakes the reopened hub", poked(b))
        assertEquals(1f, b.fade.at(again + SWAP), 0f)
        assertEquals(1f, paintOf(b).thumbFade(again + SWAP + HOLD - 1), 0f)
    }

    @Test
    fun aPivotSwitchShowsTheSharedFadeAfterTakingTheLeavingValue() {
        val m = model(0L)
        push(m, OPEN)
        val at = OPEN + HOLD + QUARTER
        assertEquals(0.03125f, m.fade.at(at), 1e-4f)
        assertTrue(m.switchTo(HUB_ARTISTS, at))
        assertEquals(0.03125f, m.switchFade, 1e-4f)
        assertEquals(1f, m.fade.at(at), 0f)
        assertSame(st.fade, m.fade)
    }

    companion object {
        private const val W = 240
        private const val H = 320
        private const val SDK = 35
        private const val OPEN = 1000L
        private const val SWAP = 300L
        private const val REOPEN = 3000L
        private const val HOLD = 1500L
        private const val QUARTER = 250L
    }
}
