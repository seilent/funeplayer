package net.seilent.funeplayer.launcher.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import net.seilent.funekit.Dpi
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.core.Section
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Layout
import net.seilent.funekit.kit.RowKind
import net.seilent.funekit.kit.Rows
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.rowInk
import net.seilent.funekit.kit.scrub.Scrub
import net.seilent.funekit.scale
import net.seilent.funeplayer.launcher.AppEntry
import net.seilent.funeplayer.launcher.AppModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class DrawerRowsTest {
    private val installed = HashMap<String, AppEntry>()
    private val model = AppModel { _, pkg -> installed.filterKeys { pkg == null || it == pkg }.values.toList() }

    private fun put(pkg: String, label: String) {
        installed[pkg] = AppEntry(pkg, "$pkg.Main", 0, label, 1, 100)
    }

    private fun shown() = drawerRows(model.rows.value).map { if (it.app == null) "[${Section.letter(it.letter)}]" else it.app!!.label }

    @Test
    fun aDividerHeadsEachLetter() {
        put("r", "99 Red")
        put("a", "Alpha")
        put("b", "Atlas")
        put("y", "ヨアソビ")
        model.load(listOf(0))
        assertEquals(listOf("[#]", "99 Red", "[a]", "Alpha", "Atlas", "[や]", "ヨアソビ"), shown())
        val rows = drawerRows(model.rows.value)
        assertEquals(RowKind.Divider, rows[0].model.kind)
        assertTrue(rows[0].model.collection)
        assertTrue(rows[1].model.art && rows[1].model.ring && rows[1].model.collection)
    }

    @Test
    fun theRowsFollowAppModelChanges() {
        put("a", "Alpha")
        put("z", "Zoo")
        model.load(listOf(0))
        assertEquals(listOf("[a]", "Alpha", "[z]", "Zoo"), shown())
        put("m", "Mail")
        model.refresh(0, listOf("m"))
        assertEquals(listOf("[a]", "Alpha", "[m]", "Mail", "[z]", "Zoo"), shown())
        installed.remove("a")
        model.drop(0, listOf("a"))
        assertEquals(listOf("[m]", "Mail", "[z]", "Zoo"), shown())
    }

    @Test
    fun aScrubLandsEachOfTheThirtyEightBucketsOnTheNearestLetterTheLaterOnATie() {
        put("r", "99 Red")
        put("a", "Alpha")
        put("m", "Mail")
        put("z", "Zoo")
        put("y", "ヨアソビ")
        model.load(listOf(0))
        val rows = drawerRows(model.rows.value)
        val divider = mapOf(0 to 0, 1 to 2, 13 to 4, 26 to 6, 34 to 8)
        val want = List(1) { 0 } + List(6) { 1 } + List(13) { 13 } + List(10) { 26 } + List(8) { 34 }
        val height = 200f
        for (b in 0 until Section.count) {
            val y = (b + 0.5f) * height / Section.count
            val bucket = Scrub.at(Section.count, y, height)
            assertEquals(b, bucket)
            assertEquals("bucket $b", divider.getValue(want[b]), drawerIndex(rows, bucket))
        }
    }

    @Test
    fun theJumpGridShowsOnlyThePresentLetters() {
        put("a", "Alpha")
        put("z", "Zoo")
        model.load(listOf(0))
        val l = drawerLetters(drawerRows(model.rows.value))
        assertEquals((0 until Section.count).filter { it == 1 || it == 26 }, (0 until Section.count).filter { l[it] })
    }

    @Test
    fun theIconTakesTheCollectionRingBoxSizeAtHubEdge() {
        val none = Insets(0, 0, 0, 0)
        val s = scale(Window(720, 1280, 35, none, none, none, none, none), Nav.None, Surface.Page)
        val top = DrawerGeo(s).top + DrawerGeo(s).pitch
        val e = Rows.artSlot(Rows.ring(s, top, DrawerRow(AppEntry("m", "m.Main", 0, "Mail", 1, 100), 0).model, false))
        assertEquals(listOf(60, 564, 147, 651), listOf(e.x0, e.y0, e.x1, e.y1))
    }

    @Test
    fun theDividerTileIsTheIconBoxAndTheNameFollowsTheIconByTileLGutter() {
        val none = Insets(0, 0, 0, 0)
        val divider = DrawerRow(null, 1).model
        val app = DrawerRow(AppEntry("m", "m.Main", 0, "Mail", 1, 100), 0).model
        val want = mapOf(
            240 to listOf(20, 13, 49, 42, 57),
            480 to listOf(40, 26, 98, 84, 114),
            720 to listOf(60, 39, 147, 126, 171),
        )
        val hub = mapOf(240 to 46, 480 to 92, 720 to 138)
        for ((w, h) in listOf(240 to 320, 480 to 800, 720 to 1280)) {
            val s = scale(Window(w, h, 35, none, none, none, none, none), Nav.None, Surface.Page)
            val e = Rows.artSlot(Rows.ring(s, 0, app, false))
            val t = Rows.divider(s, 0, divider.collection, 0f, divider.appTile)
            val lines = Layout.row(s, 0, collection = true, bold = false, countLine = false, twoLine = false, ring = true, appTile = true)
            assertEquals("$w icon", want.getValue(w).take(4), listOf(e.x0, e.y0, e.x1, e.y1))
            assertEquals("$w divider", want.getValue(w), listOf(t.x0, t.y0, t.x1, t.y1, lines.titleX))
            assertEquals("$w pen", lines.titleX * PEN, lines.titleX64)
            assertEquals("$w hub divider", hub.getValue(w), Rows.divider(s, 0, collection = true, label = 0f).w)
        }
    }

    @Test
    fun onTheP2160PageTheIconBoxAndTheNameTakeThePagePxAndHomeKeepsTheFitPx() {
        val none = Insets(0, 0, 0, 0)
        val w = Window(1080, 2160, 34, none, none, none, none, none, Dpi(403.411f, 403.411f, 440, 1080, 2160, 1, 1080, 2160))
        val page = scale(w, Nav.None, Surface.Page)
        val home = scale(w, Nav.None, Surface.Home)
        val app = DrawerRow(AppEntry("m", "m.Main", 0, "Mail", 1, 100), 0).model
        val e = Rows.artSlot(Rows.ring(page, 0, app, false))
        val lines = Layout.row(page, 0, collection = true, bold = false, countLine = false, twoLine = false, ring = true, appTile = true)
        assertEquals(listOf(59, 38, 145, 124, 169), listOf(e.x0, e.y0, e.x1, e.y1, lines.titleX))
        assertEquals(163, Rows.pitch(page, true))
        assertEquals(86, Rows.appTile(page, 0, true).w)
        assertEquals(131, Rows.appTile(home, 0, true).w)
    }

    @Test
    fun theNameCapInkIsCentredOnTheIcon() {
        val none = Insets(0, 0, 0, 0)
        val density = Density(1f)
        val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
        val m = TextMeasurer(fonts, density, LayoutDirection.Ltr)
        val row = DrawerRow(AppEntry("m", "m.Main", 0, "Mail", 1, 100), 0)
        for ((w, h) in listOf(240 to 320, 480 to 800, 720 to 1280)) {
            val s = scale(Window(w, h, 35, none, none, none, none, none), Nav.None, Surface.Page)
            val ink = rowInk(m, fonts, row.model, s, density, true, null)
            val e = Rows.artSlot(ink.spot!!)
            val name = ink.lines.title + (ink.primary.inkTop + ink.primary.inkBottom) / 2
            assertEquals("$w cap ink centre", (e.y0 + e.y1) / 2f, name, CENTRE_PX)
        }
    }

    private fun drawn(d: Drawer, m: TextMeasurer, fonts: FontFamily.Resolver, density: Density, r: DrawerRow, i: Int): IntArray {
        val img = ImageBitmap(WIDTH, d.geo.pitch)
        CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(img), Size(WIDTH.toFloat(), d.geo.pitch.toFloat())) {
            drawRect(Ink.bg, Offset.Zero, size)
            drawerRow(d, d.ink(m, fonts, density, r, true, null), d.look(i, r.app != null, 0L), Ink.white, true, null)
        }
        return IntArray(WIDTH * d.geo.pitch).also { img.readPixels(it) }
    }

    @Test
    fun theFocusedAppRowDrawsNoBarAndAFocusedDividerKeepsItsIdleBorder() {
        val none = Insets(0, 0, 0, 0)
        val density = Density(1f)
        val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
        val m = TextMeasurer(fonts, density, LayoutDirection.Ltr)
        val s = scale(Window(WIDTH, 1280, 35, none, none, none, none, none), Nav.None, Surface.Page)
        put("m", "Mail")
        model.load(listOf(0))
        val rows = drawerRows(model.rows.value)
        val d = Drawer(s, chromeOf(m, fonts, s, density, DRAWER, emptyList(), null), DrawerState().also { it.reset(rows) })
        assertEquals(1, d.focus.row)
        val app = drawn(d, m, fonts, density, rows[1], 1)
        fun red(px: IntArray, x: Int, y: Int) = px[y * WIDTH + x] shr 16 and 0xFF
        val bg = Ink.bg.toArgb() shr 16 and 0xFF
        for (y in 0 until d.geo.pitch) for (x in 36 until 42) assertEquals("app row at ($x, $y)", bg, red(app, x, y))
        d.focus.set(0, rows.size, 0L, false)
        assertEquals(0, d.focus.row)
        val divider = drawn(d, m, fonts, density, rows[0], 0)
        assertEquals(Math.round(bg + (0xFF - bg) * 0.4f).toDouble(), red(divider, 100, 39).toDouble(), 3.0)
        assertEquals(bg, red(divider, 100, 42))
        assertEquals(bg, red(divider, 63, 80))
        for (y in 0 until d.geo.pitch) for (x in 36 until 42) assertEquals("divider row at ($x, $y)", bg, red(divider, x, y))
    }

    private companion object {
        const val CENTRE_PX = 1f
        const val PEN = 64
        const val WIDTH = 720
    }
}
