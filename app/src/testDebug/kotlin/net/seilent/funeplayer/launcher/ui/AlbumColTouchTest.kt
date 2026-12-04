package net.seilent.funeplayer.launcher.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.rememberTextMeasurer
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rememberCovers
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.kit.touch.Swipes
import net.seilent.funekit.kit.touch.arbiter
import net.seilent.funekit.scale
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.albcol.AlbumColLayer
import net.seilent.funekit.screens.music.albcol.AlbumColModel
import net.seilent.funekit.screens.music.albcol.albumColDraw
import net.seilent.funekit.screens.music.album.albumHeaderSide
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
class AlbumColTouchTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(W, H, SDK, none, none, none, none, none), Nav.None, Surface.Page)
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private val sheets = ArrayList<SheetTarget>()
    private val jumps = ArrayList<Int>()

    private fun column(): AlbumColModel {
        val m = AlbumColModel(0L, 0)
        rule.setContent {
            FuneTheme(s) {
                val a = remember { Arbiter(s) }
                val chrome = rememberAlbumChrome(s)
                val tm = rememberTextMeasurer()
                val fonts = LocalFontFamilyResolver.current
                val density = LocalDensity.current
                val covers = rememberCovers()
                val draw = remember(m) { albumColDraw(m, s, tm, fonts, density, covers, albumHeaderSide(tm, fonts, s, density, covers, chrome), Ink.white, true) }
                Box(Modifier.pxSize(s.widthPx, s.heightPx).arbiter(a, Swipes(false, false, false, { false }, { _, _ -> }))) {
                    AlbumColLayer(
                        m, draw, chrome, music, a, { 0L },
                        live = true, visible = true, frozen = false, hideFocus = false, snap = 0,
                        onBack = {}, onJump = { jumps += it }, onAlbum = {},
                        onSheet = { t ->
                            sheets += t
                            true
                        },
                    )
                }
            }
        }
        rule.waitForIdle()
        assertTrue("premise: the column loaded", m.count > 0)
        rule.mainClock.autoAdvance = false
        return m
    }

    private fun rowY(m: AlbumColModel, r: Int): Float {
        val g = m.geo!!
        val y = g.boxTop + m.track.topOf(r) - m.track.q + (m.track.topOf(r + 1) - m.track.topOf(r)) / 2
        assertTrue("premise: row $r lies in the view", y >= g.boxTop && y < g.bottom)
        return y.toFloat()
    }

    private fun hold(y: Float) {
        rule.onRoot().performTouchInput { down(Offset(X, y)) }
        rule.mainClock.advanceTimeBy(Tok.input_keyHoldMs.toLong(), ignoreFrameDuration = true)
        rule.mainClock.advanceTimeByFrame()
        rule.onRoot().performTouchInput { up() }
        rule.mainClock.advanceTimeByFrame()
    }

    @Test
    fun aHoldOnAnEntryGivesItsAlbumSheetAndOnALetterRowNone() {
        val m = column()
        val first = m.track.rowAt(m.track.q)
        val letter = (first until m.count).first { m.letterAt(it) >= 0 }
        hold(rowY(m, letter))
        assertEquals("a hold on a letter row opens nothing", emptyList<SheetTarget>(), sheets)
        assertEquals("the refused hold taps at its up", listOf(m.letterAt(letter)), jumps)
        val r = (first until m.count).first { m.letterAt(it) < 0 && m.row(it) != null }
        hold(rowY(m, r))
        val t = sheets.single()
        assertEquals(SheetKind.Album, t.kind)
        assertEquals(Listing.AlbumTracks(m.row(r)!!.id), t.listing)
        assertEquals(Kind.Album, t.pin)
        assertEquals(SheetFrom.AlbumCol, t.from)
    }

    companion object {
        private const val SDK = 35
        private const val W = 720
        private const val H = 1280
        private const val X = 360f
    }
}
