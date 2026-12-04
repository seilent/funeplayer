package net.seilent.funeplayer.launcher.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.rememberTextMeasurer
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Edges
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rememberCovers
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.kit.touch.Swipes
import net.seilent.funekit.kit.touch.arbiter
import net.seilent.funekit.scale
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.album.AlbumLayer
import net.seilent.funekit.screens.music.album.AlbumGeo
import net.seilent.funekit.screens.music.album.AlbumModel
import net.seilent.funekit.screens.music.album.albumDraw
import net.seilent.funekit.screens.music.album.rememberAlbumChrome
import net.seilent.funekit.screens.music.overlay.SheetFrom
import net.seilent.funekit.screens.music.overlay.SheetKind
import net.seilent.funekit.screens.music.overlay.SheetTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class AlbumTouchTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(W, H, SDK, none, none, none, none, none), Nav.None, Surface.Page)
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private val plays = ArrayList<Int>()
    private val sheets = ArrayList<SheetTarget>()
    private var backs = 0

    private var header: Edges? = null

    private fun album(): AlbumModel {
        val head = runBlocking {
            val v = fake.library.view()
            val n = v.page(Listing.Albums, 0, 0).total
            v.page(Listing.Albums, 0, n).rows.first { (it.count ?: 0) == TRACKS }
        }
        val m = AlbumModel(0L, head.id).also { it.head = head }
        rule.setContent {
            FuneTheme(s) {
                val a = remember { Arbiter(s) }
                val chrome = rememberAlbumChrome(s).also { header = it.headerBox() }
                val tm = rememberTextMeasurer()
                val fonts = LocalFontFamilyResolver.current
                val density = LocalDensity.current
                val covers = rememberCovers()
                val draw = remember(m) { albumDraw(m, s, tm, fonts, density, covers, chrome, Ink.white, true) }
                Box(Modifier.pxSize(s.widthPx, s.heightPx).arbiter(a, Swipes(false, false, false, { false }, { _, _ -> }))) {
                    AlbumLayer(
                        m, draw, chrome, music, a, { 0L },
                        live = true, visible = true, frozen = false, hideFocus = false, snap = 0,
                        onBack = { backs++ },
                        onPlay = { r ->
                            plays += r
                            true
                        },
                        onSheet = { t ->
                            sheets += t
                            true
                        },
                    )
                }
            }
        }
        rule.waitForIdle()
        assertEquals("premise: the album rows loaded", TRACKS, m.count)
        assertTrue("premise: the album window holds row 0", m.row(0) != null)
        return m
    }

    private fun scrollTo(m: AlbumModel, q: Int) {
        rule.runOnUiThread {
            m.lists.first().toPx(q)
            Snapshot.sendApplyNotifications()
        }
        rule.waitForIdle()
        assertEquals("premise: the list sits at $q", q, m.track.q)
    }

    private fun tap(x: Float, y: Float) {
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
        rule.waitForIdle()
    }

    @Test
    fun atTheTopADownAboveTheRowsTakesNoTapAndNoDrag() {
        val m = album()
        assertTrue("premise: the down lies right of the art", RIGHT_OF_ART >= AlbumGeo(s).artRect(0).x1)
        tap(RIGHT_OF_ART, ABOVE_ROWS)
        assertEquals(emptyList<Int>(), plays)
        rule.onRoot().performTouchInput {
            down(Offset(RIGHT_OF_ART, ABOVE_ROWS))
            moveBy(Offset(0f, -DRAG))
            up()
        }
        rule.waitForIdle()
        assertEquals(0, m.track.q)
        assertEquals(emptyList<Int>(), plays)
    }

    @Test
    fun aDownOnTheMovingRowsTopTakesRowZeroOnceTheBlockCollapses() {
        val m = album()
        scrollTo(m, LIFTED)
        assertEquals("premise: the moving rows top", ROWS_TOP_LIFTED, m.geo!!.top - m.track.lift)
        tap(X, ABOVE_ROWS)
        assertEquals(listOf(0), plays)
    }

    @Test
    fun aRowTapAsksThePlayOpenOnceWithItsIndex() {
        val m = album()
        val g = m.geo!!
        tap(X, (g.top + 2 * g.pitch + g.pitch / 2).toFloat())
        assertEquals(listOf(2), plays)
    }

    @Test
    fun theHeaderTapBacksOnceAndItsBoxSpansTheAlbumsWord() {
        album()
        tap(X, HEADER_Y)
        assertEquals(1, backs)
        assertEquals(emptyList<Int>(), plays)
        val box = requireNotNull(header)
        val below = box.y1 + PAST
        assertTrue("premise: the tap below the header band lands above the art", below < AlbumGeo(s).artRect(0).y0)
        tap(X, below.toFloat())
        assertEquals("a tap under the albums word takes nothing", 1, backs)
        assertEquals(emptyList<Int>(), plays)
    }

    @Test
    fun aRowHeldForTheHoldTimeOpensItsSongSheetAndAShorterHoldTaps() {
        val m = album()
        val g = m.geo!!
        val y = (g.top + 2 * g.pitch + g.pitch / 2).toFloat()
        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput { down(Offset(X, y)) }
        rule.mainClock.advanceTimeBy(SHORT_MS, ignoreFrameDuration = true)
        assertEquals("a hold under the hold time opens nothing", emptyList<SheetTarget>(), sheets)
        rule.onRoot().performTouchInput { up() }
        rule.mainClock.advanceTimeByFrame()
        assertEquals("its up taps the row", listOf(2), plays)
        plays.clear()
        rule.onRoot().performTouchInput { down(Offset(X, y)) }
        rule.mainClock.advanceTimeBy(Tok.input_keyHoldMs.toLong(), ignoreFrameDuration = true)
        rule.mainClock.advanceTimeByFrame()
        assertEquals("the hold opens one sheet", 1, sheets.size)
        val t = sheets.single()
        assertEquals(SheetKind.Song, t.kind)
        assertEquals(Listing.AlbumTracks(m.id), t.listing)
        assertEquals(2, t.start)
        assertEquals(SheetFrom.Album, t.from)
        rule.onRoot().performTouchInput { up() }
        rule.mainClock.advanceTimeByFrame()
        assertEquals("the up after a taken hold plays nothing", emptyList<Int>(), plays)
    }

    companion object {
        private const val SHORT_MS = 300L
        private const val SDK = 35
        private const val W = 720
        private const val H = 1280
        private const val TRACKS = 8
        private const val X = 360f
        private const val RIGHT_OF_ART = 500f
        private const val ABOVE_ROWS = 500f
        private const val DRAG = 300f
        private const val LIFTED = 486
        private const val ROWS_TOP_LIFTED = 456
        private const val HEADER_Y = 100f
        private const val PAST = 20
    }
}
