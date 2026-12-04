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
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Word
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.stack.PagePaint
import net.seilent.funekit.kit.stack.Turn
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.scale
import net.seilent.funekit.api.Listing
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
import net.seilent.funekit.screens.music.album.AlbumGeo
import net.seilent.funekit.screens.music.album.AlbumModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageThumbTest {
    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(W, H, SDK, none, none, none, none, none), Nav.None, Surface.Page)
    private val geo = AlbumGeo(s)
    private val fake = frozenFake(FakeSet.Main)
    private val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
    private val density = Density(1f)
    private val chrome = Chrome(s, Word.none, emptyList())
    private val env = MusicEnv(s, s, TextMeasurer(fonts, density, LayoutDirection.Ltr), fonts, density, null, groundBands(s.heightPx, true), Ink.white, true, Arbiter(s), { 0L }, {}, s)
    private val types = MusicTypes(env, { -1 }, MusicChromes(chrome, chrome, chrome, chrome, chrome, chrome, chrome), RuntimeEnvironment.getApplication())

    private fun model(entry: Long): AlbumModel = runBlocking {
        val v = fake.library.view()
        val n = v.page(Listing.Albums, 0, 0).total
        val id = v.page(Listing.Albums, 0, n).rows.first { it.title == COBALT }.id
        val m = AlbumModel(entry, id)
        m.geometry(geo)
        m.load(v)
        m.show(v, 0, m.total - 1)
        m.track.count(m.count, 0)
        m
    }

    private fun paintOf(m: AlbumModel): PagePaint = requireNotNull(types.side(m))

    private fun thumbOf(m: AlbumModel): PageThumb = requireNotNull(types.thumb(m))

    private fun screen(m: AlbumModel) = Screen.Music(MusicEntry(m.entry, MusicPage.Album(m.id)))

    private fun turn(m: AlbumModel, at: Long, push: Boolean) =
        pageThumbsAtTurn(Turn(if (push) MoveKind.T3 else MoveKind.T4, null, screen(m), false, false, at)) { thumbOf(m) }

    private fun swap(m: AlbumModel, at: Long) = pageThumbAtSwap(screen(m), at) { thumbOf(m) }

    private fun poked(m: AlbumModel): Boolean = m.wake.tryReceive().isSuccess

    @Test
    fun anAlbumPageTracksItsThumbAtTheTurnStartAndShowsItAtTheSwap() {
        val m = model(0L)
        assertTrue("the album outgrows its view", thumbOf(m).on)
        turn(m, OPEN, true)
        assertTrue("the turn start wakes the page", poked(m))
        assertEquals(1f, paintOf(m).thumbFade(OPEN), 0f)
        swap(m, OPEN + SWAP)
        assertTrue("the swap wakes the page", poked(m))
        assertFalse(poked(m))
        assertEquals(1f, paintOf(m).thumbFade(OPEN + SWAP + HOLD - 1), 0f)
        val again = OPEN + SWAP + REOPEN
        turn(m, again, false)
        assertEquals("a turn 3000 ms after the last show", 0f, paintOf(m).thumbFade(again), 0f)
        swap(m, again + SWAP)
        assertEquals("a swap onto the page shows it again", 1f, m.fade.at(again + SWAP), 0f)
    }

    companion object {
        private const val W = 720
        private const val H = 1280
        private const val SDK = 35
        private const val OPEN = 1000L
        private const val SWAP = 167L
        private const val HOLD = 1500L
        private const val REOPEN = 3000L
        private const val COBALT = "Cobalt Rooms"
    }
}
