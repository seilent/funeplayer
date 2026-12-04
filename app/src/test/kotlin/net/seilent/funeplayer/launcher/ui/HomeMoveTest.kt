package net.seilent.funeplayer.launcher.ui

import android.graphics.Bitmap
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Roles
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Glyph
import net.seilent.funekit.kit.Band
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.JumpCells
import net.seilent.funekit.kit.JumpGrid
import net.seilent.funekit.kit.JumpInk
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.MenuInk
import net.seilent.funekit.kit.MenuPlan
import net.seilent.funekit.kit.RowInk
import net.seilent.funekit.kit.ThumbRect
import net.seilent.funekit.kit.Word
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.home.HomeLook
import net.seilent.funekit.kit.home.HomeMenu
import net.seilent.funekit.kit.home.homeInk
import net.seilent.funekit.kit.home.homeMenu
import net.seilent.funekit.kit.motion.MoveForms
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.NpForm
import net.seilent.funekit.kit.motion.PageMove
import net.seilent.funekit.kit.motion.Part
import net.seilent.funekit.kit.motion.Prop
import net.seilent.funekit.kit.motion.arriveGroup
import net.seilent.funekit.kit.quickplay.QpData
import net.seilent.funekit.kit.quickplay.QpLayout
import net.seilent.funekit.kit.quickplay.QuickplayState
import net.seilent.funekit.kit.quickplay.qpBoxes
import net.seilent.funekit.kit.quickplay.qpInk
import net.seilent.funekit.kit.quickplay.qpTiles
import net.seilent.funekit.kit.quickplay.quickplay
import net.seilent.funekit.kit.stack.DrawRecord
import net.seilent.funekit.kit.stack.HomeMove
import net.seilent.funekit.kit.stack.HomePaint
import net.seilent.funekit.kit.stack.HomeSide
import net.seilent.funekit.kit.stack.MovePaint
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PagePaint
import net.seilent.funekit.kit.stack.PageSide
import net.seilent.funekit.kit.stack.Turn
import net.seilent.funekit.kit.stack.moveCtx
import net.seilent.funekit.kit.touch.ListTouch
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.screens.host.LauncherHomePaint
import net.seilent.funekit.screens.host.homeStarting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.coroutines.EmptyCoroutineContext
import net.seilent.funekit.kit.touch.Kind as TouchKind

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class HomeMoveTest {
    private val none = Insets(0, 0, 0, 0)
    private val s: Scale = scale(Window(1080, 2160, 35, none, none, none, none, none), Nav.None, Surface.Home)
    private val unit = Density(1f)
    private val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
    private val measurer = TextMeasurer(fonts, unit, LayoutDirection.Ltr)
    private val keys = homeKeys(false)
    private val ink = homeInk(measurer, fonts, s, unit, keys, homeSub(""))
    private val geo = HomeGeo(s, keys.size)
    private val menu = HomeMenu(keys.size)
    private val item = keys.indexOf(HomeKey.Apps)
    private val forms = MoveForms.board(s.board)
    private val chrome = chromeOf(measurer, fonts, s, unit, "apps", emptyList(), null)

    private class Bases : DrawRecord {
        var ty = 0f
        val base = mutableMapOf<String, Float>()
        val alpha = mutableMapOf<String, Float>()

        override fun move(dx: Float, dy: Float, block: () -> Unit) {
            ty += dy
            block()
            ty -= dy
        }

        override fun zoom(z: Float, px: Float, py: Float, block: () -> Unit) = block()

        override fun fade(f: Float, block: () -> Unit) = block()

        override fun clip(x0: Float, y0: Float, x1: Float, y1: Float, block: () -> Unit) = block()

        override fun skip(reason: String, block: () -> Unit) = block()

        override fun hide(reason: String, block: () -> Unit) = block()

        override fun on(c: Color, block: () -> Unit) = block()

        override fun word(name: String, wd: Word, x: Float, base: Float, alpha: Float, color: Color) {
            this.base[name] = base + ty
            this.alpha[name] = alpha
        }

        override fun ring(name: String, c: Offset, d: Float, alpha: Float) {
            base[name] = c.y + ty
        }

        override fun glyphs(name: String, gs: List<Glyph>, c: Offset, slot: Float, alpha: Float, ringD: Float, ringStroke: Float) = Unit

        override fun row(name: String, ink: RowInk, s: Scale, w: Int, alpha: Float, focused: Boolean, press: Float, glow: Boolean, accent: Color, accentOff: Boolean, focusShown: Boolean) = Unit

        override fun thumbParts(name: String, r: ThumbRect, alpha: Float, bands: List<Band>, accent: Color) = Unit

        override fun chrome(name: String, c: Chrome, now: Long, w: Int) = Unit

        override fun jump(name: String, g: JumpGrid, ink: JumpInk, cells: JumpCells, s: Scale, off: Float, now: Long, h: Int) = Unit

        override fun menuRegions(name: String, menu: Menu, ink: MenuInk, plan: MenuPlan, s: Scale, now: Long, w: Int, h: Int, accent: Color, accentOff: Boolean) = Unit
    }

    private val homePaint = object : HomePaint {
        override val quickplay = false

        override fun peekAlpha(at: Long) = 0f

        override fun baseline(item: Int) = geo.baseline(item)

        override fun DrawScope.peek(alpha: Float, now: Long, rec: DrawRecord?) = Unit

        override fun DrawScope.home(look: HomeMove, now: Long, rec: DrawRecord?) =
            homeMenu(ink, menu, geo, menu.restAt(now, false), HomeLook(look.items, look.sel, look.selAlpha, look.sub), look.off, rec)
    }

    private val page = object : PagePaint {
        override val chrome: Chrome = this@HomeMoveTest.chrome
        override val header: Word = this@HomeMoveTest.chrome.header
        override val item = this@HomeMoveTest.item
        override val grounded = true
        override val kind = PageKind.Plain
        override val top = 0
        override val bottom = s.heightPx
        override val count = 0

        override fun rowY(i: Int) = 0

        override fun DrawScope.ground(leave: Float, arrive: Float) = Unit

        override fun DrawScope.row(i: Int, y: Int, now: Long, rec: DrawRecord?, name: String) = Unit
    }

    private fun draw(block: DrawScope.(Bases) -> Unit): Bases {
        val rec = Bases()
        val img = ImageBitmap(s.widthPx, geo.contentPx)
        CanvasDrawScope().draw(unit, LayoutDirection.Ltr, Canvas(img), Size(s.widthPx.toFloat(), geo.contentPx.toFloat())) { block(rec) }
        return rec
    }

    private fun t2WordY0(off: Float): Float =
        moveCtx(Turn(MoveKind.T2, null, "drawer", false), HomeSide(s, homePaint, off), null, PageSide(s, page), forms).ends.wordY0

    @Test
    fun theT2WordStartsWhereTheMoveDrawsTheHomeItemAtAFractionalOffset() {
        val sp = s.stdPpu
        val b = geo.baseline(item)
        assertEquals(4.5f, sp, 1e-4f)
        assertNotEquals(Math.round((b - OFF) * sp), px(b, sp) - Math.round(OFF * sp))
        val y0 = t2WordY0(OFF)
        assertEquals(Math.round((b - OFF) * sp).toFloat(), y0, 0f)
        val rec = draw { with(homePaint) { home(HomeMove(1f, item, 1f, 1f, OFF), 0L, it) } }
        assertEquals(y0, rec.base.getValue("home.item$item"), 0f)
        assertEquals(Math.round((geo.watermarkBaseline - OFF) * sp).toFloat(), rec.base.getValue("home.watermark"), 0f)
    }

    @Test
    fun aHomeRestingOnALandedAimDrawsItsItemWhereTheT2WordStarts() {
        val at = Math.round(OFF * s.stdPpu)
        menu.rest(OFF, at)
        assertEquals(OFF, menu.off(at, geo), 0f)
        val rec = draw { r ->
            r.move(0f, -at.toFloat()) {
                translate(0f, -at.toFloat()) { homeMenu(ink, menu, geo, menu.restAt(0L, false), null, menu.shift(geo) { at }, r) }
            }
        }
        assertEquals(t2WordY0(menu.off(at, geo)), rec.base.getValue("home.item$item"), 0f)
        menu.moved(at + 1)
        assertEquals(0f, menu.shift(geo) { at + 1 }, 0f)
        assertEquals(geo.offU(at + 1), menu.off(at + 1, geo), 0f)
    }

    private inner class Slide(val hs: Scale) {
        val keys = homeKeys(false)
        val ink = homeInk(measurer, fonts, hs, unit, keys, homeSub(""))
        val geo = HomeGeo(hs, keys.size)
        val menu = HomeMenu(keys.size)
        val qink = qpInk(measurer, fonts, hs, unit)
        val l = QpLayout(hs, qpTiles(QpData.EMPTY), qink.hint.size)
        val qp = QuickplayState().also { it.data = QpData.EMPTY }
        val scope = CoroutineScope(EmptyCoroutineContext)
        val qpTouch = ListTouch(TouchKind.Quickplay, LazyListState(), hs, scope)
        val home = LauncherHomePaint(geo, ink, menu, false, l, qink, qp, qpBoxes(measurer, fonts, l, unit, null), qpTouch)
        val move = PageMove()
        val paint = MovePaint(move)

        fun start(at: Long) {
            val e = paint.ends(Turn(MoveKind.T2w, null, "drawer", false, false, at), HomeSide(hs, home, 0f), null, PageSide(hs, page), forms)
            move.start(MoveKind.T2w, at, e, forms)
            move.release(arriveGroup + Part.Ground, at)
        }

        fun bitmap(block: DrawScope.() -> Unit): Bitmap {
            val img = ImageBitmap(hs.widthPx, hs.heightPx)
            CanvasDrawScope().draw(unit, LayoutDirection.Ltr, Canvas(img), Size(hs.widthPx.toFloat(), hs.heightPx.toFloat())) { block() }
            return img.asAndroidBitmap()
        }

        fun moved(at: Long) = bitmap { with(paint) { drawMove(at, null) } }

        fun rest(at: Long) = bitmap {
            with(home) { peek(peekAlpha(at), at, null) }
            homeMenu(ink, menu, geo, menu.restAt(at, false), null, 0f, null)
        }
    }

    private fun slides() = listOf(Slide(scale(Window(720, 1280, 35, none, none, none, none, none), Nav.None, Surface.Home)), Slide(s))

    @Test
    fun aT7RingFrameDrawsAHomeBandWithTheRestSubtitleAlpha() {
        var seen: HomeMove? = null
        val ring = object : HomePaint by homePaint {
            override fun DrawScope.home(look: HomeMove, now: Long, rec: DrawRecord?) {
                seen = look
                with(homePaint) { home(look, now, rec) }
            }
        }
        val move = PageMove()
        val paint = MovePaint(move)
        paint.npForm = NpForm.Ring
        val e = paint.ends(Turn(MoveKind.T7, null, "np", false), HomeSide(s, ring, 0f), null, PageSide(s, page), forms)
        move.start(MoveKind.T7, 0L, e, forms)
        assertEquals(NpForm.Ring, e.npForm)
        assertEquals(0f, move.at(Part.NpLeave, Prop.X, 0L), 0f)
        assertEquals(1f, move.at(Part.NpLeave, Prop.A, 0L), 0f)
        draw { with(paint) { drawMove(0L, null) } }
        assertEquals(Roles.homeSubtitle.alpha, requireNotNull(seen).sub, 0f)
    }

    @Test
    fun aT2wFrameAtZeroIsHomeAtRestWithThePeek() {
        for (d in slides()) {
            d.start(0L)
            assertEquals(1f, d.move.at(Part.Home, Prop.A, 0L), 0f)
            assertEquals(0f, d.move.at(Part.Content, Prop.A, 0L), 0f)
            assertTrue("${d.hs.widthPx} wide", d.moved(0L).sameAs(d.rest(0L)))
        }
    }

    @Test
    fun aSwipeDuringAHomeEnterAndAPressDrawsTheLandedRest() {
        for (d in slides()) {
            d.menu.enter(ENTER_AT)
            d.menu.down(PRESSED, COMMIT - PRESS_FOR)
            val before = d.rest(COMMIT)
            val touch = ListTouch(TouchKind.List, LazyListState(), d.hs, d.scope)
            val t = Turn<Screen>(MoveKind.T2w, null, Screen.Drawer, false, false, COMMIT)
            homeStarting(t, d.menu, touch)
            moveStart(t, ListTouch(TouchKind.List, LazyListState(), d.hs, d.scope))
            val landed = d.rest(COMMIT)
            assertFalse("the rest before the land differs at ${d.hs.widthPx} wide", before.sameAs(landed))
            d.start(COMMIT)
            assertTrue("${d.hs.widthPx} wide", d.moved(COMMIT).sameAs(landed))
        }
    }

    @Test
    fun theT8EndFrameDrawsHomeWithTheRestSubtitleAlpha() {
        var seen: HomeMove? = null
        val tap = object : HomePaint by homePaint {
            override fun DrawScope.home(look: HomeMove, now: Long, rec: DrawRecord?) {
                seen = look
                with(homePaint) { home(look, now, rec) }
            }
        }
        val move = PageMove()
        val paint = MovePaint(move)
        paint.npForm = NpForm.Page
        val e = paint.ends(Turn(MoveKind.T8, "np", null, true), HomeSide(s, tap, 0f), PageSide(s, page), null, forms)
        move.start(MoveKind.T8, 0L, e, forms)
        val end = (0L..5000L).first {
            move.at(Part.NpUnder, Prop.A, it) == 1f && move.at(Part.NpUnder, Prop.R, it) == 0f &&
                move.at(Part.NpUnder, Prop.X, it) == 0f && move.at(Part.NpUnder, Prop.Y, it) == 0f
        }
        draw { with(paint) { drawMove(end, null) } }
        assertNotNull(seen)
        assertEquals(Roles.homeSubtitle.alpha, seen!!.sub, 0f)
    }

    companion object {
        private const val OFF = 7.7f
        private const val PRESSED = 2
        private const val ENTER_AT = 900L
        private const val COMMIT = 1000L
        private const val PRESS_FOR = 30L
    }

    @Test
    fun theHomeSideDrawsTheWatermarkOnlyWhenTheMoveAsksForIt() {
        val sl = Slide(s)
        val off = draw { r -> with(sl.home) { home(HomeMove(0.5f, -1, 0f, 0f, 0f, false), 0L, r) } }
        assertEquals(0f, off.alpha["home.watermark"] ?: 0f, 0f)
        val on = draw { r -> with(sl.home) { home(HomeMove(0.5f, -1, 0f, 0f, 0f, true), 0L, r) } }
        assertEquals(Roles.watermark.alpha * 0.5f, on.alpha.getValue("home.watermark"), 1e-6f)
    }
}
