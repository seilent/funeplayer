package net.seilent.funeplayer.launcher.sheet

import android.graphics.Bitmap
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import net.seilent.funekit.Dpi
import net.seilent.funekit.Fonts
import net.seilent.funekit.Nav
import net.seilent.funekit.Platform
import net.seilent.funekit.Role
import net.seilent.funekit.Roles
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.core.Section
import net.seilent.funekit.gen.Glyphs
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Accent
import net.seilent.funekit.kit.Covers
import net.seilent.funekit.kit.Edges
import net.seilent.funekit.kit.JumpCells
import net.seilent.funekit.kit.JumpGrid
import net.seilent.funekit.kit.JumpInk
import net.seilent.funekit.kit.NavGround
import net.seilent.funekit.kit.Play
import net.seilent.funekit.kit.Rows
import net.seilent.funekit.kit.Scheme
import net.seilent.funekit.kit.StatusBox
import net.seilent.funekit.kit.StatusInk
import net.seilent.funekit.kit.StatusState
import net.seilent.funekit.kit.StatusText
import net.seilent.funekit.kit.Tiles
import net.seilent.funekit.kit.Word
import net.seilent.funekit.kit.chrome
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.home.HomeInk
import net.seilent.funekit.kit.home.HomeMenu
import net.seilent.funekit.kit.home.homeInk
import net.seilent.funekit.kit.home.homeMenu
import net.seilent.funekit.kit.jumpGrid
import net.seilent.funekit.kit.motion.Curves
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.PageMove
import net.seilent.funekit.kit.navBand
import net.seilent.funekit.kit.npStatus
import net.seilent.funekit.kit.pageGround
import net.seilent.funekit.kit.pen64
import net.seilent.funekit.kit.penPx
import net.seilent.funekit.kit.quickplay.QP_PLAYING
import net.seilent.funekit.kit.quickplay.QpBoxes
import net.seilent.funekit.kit.quickplay.QpData
import net.seilent.funekit.kit.quickplay.QpInk
import net.seilent.funekit.kit.quickplay.QpItem
import net.seilent.funekit.kit.quickplay.QpKind
import net.seilent.funekit.kit.proj.M3
import net.seilent.funekit.kit.quickplay.QpLayout
import net.seilent.funekit.kit.quickplay.QpPan
import net.seilent.funekit.kit.quickplay.QuickplayState
import net.seilent.funekit.kit.quickplay.qpAlpha
import net.seilent.funekit.kit.quickplay.qpBoxes
import net.seilent.funekit.kit.quickplay.qpFront
import net.seilent.funekit.kit.quickplay.qpInk
import net.seilent.funekit.kit.quickplay.qpOff
import net.seilent.funekit.kit.quickplay.qpPanel
import net.seilent.funekit.kit.quickplay.qpTiles
import net.seilent.funekit.kit.quickplay.qpWordRecords
import net.seilent.funekit.kit.roleStyle
import net.seilent.funekit.kit.scrub.Scrub
import net.seilent.funekit.kit.statusLine
import net.seilent.funekit.kit.statusRow
import net.seilent.funekit.kit.stack.MovePaint
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.thumb
import net.seilent.funekit.kit.tileGlowReach
import net.seilent.funekit.kit.touch.ListTouch
import net.seilent.funekit.kit.touch.RowTrack
import net.seilent.funekit.kit.word
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.sheet.Box
import net.seilent.funekit.sheet.Dev
import net.seilent.funekit.sheet.Kind
import net.seilent.funekit.sheet.Mark
import net.seilent.funekit.sheet.Phones
import net.seilent.funekit.sheet.Regions
import net.seilent.funekit.sheet.Render
import net.seilent.funekit.sheet.Sheet
import net.seilent.funekit.sheet.Tile
import net.seilent.funekit.api.ArtRef
import net.seilent.funeplayer.launcher.AppEntry
import net.seilent.funeplayer.launcher.AppModel
import net.seilent.funeplayer.launcher.ui.DRAWER
import net.seilent.funeplayer.launcher.ui.Drawer
import net.seilent.funeplayer.launcher.ui.DrawerPagePaint
import net.seilent.funeplayer.launcher.ui.DrawerRow
import net.seilent.funeplayer.launcher.ui.DrawerState
import net.seilent.funeplayer.launcher.ui.HomeKey
import net.seilent.funekit.screens.host.LauncherHomePaint
import net.seilent.funeplayer.launcher.ui.Screen
import net.seilent.funeplayer.launcher.ui.appsNames
import net.seilent.funeplayer.launcher.ui.appsSub
import net.seilent.funeplayer.launcher.ui.appsSubMax64
import net.seilent.funeplayer.launcher.ui.clockText
import net.seilent.funeplayer.launcher.ui.drawerIndex
import net.seilent.funeplayer.launcher.ui.drawerLetters
import net.seilent.funeplayer.launcher.ui.drawerRow
import net.seilent.funeplayer.launcher.ui.drawerRows
import net.seilent.funeplayer.launcher.ui.homeKeys
import net.seilent.funekit.screens.host.homeRingAt
import net.seilent.funeplayer.launcher.ui.homeSub
import net.seilent.funekit.screens.host.homeT6
import net.seilent.funekit.screens.host.panFrame
import net.seilent.funeplayer.launcher.ui.launcherSides
import net.seilent.funekit.screens.host.panMenuLook
import net.seilent.funekit.screens.host.panRingLook
import net.seilent.funekit.screens.host.projectedBounds
import net.seilent.funekit.screens.host.qpRingCut
import net.seilent.funeplayer.launcher.ui.subWidth64
import net.seilent.funeplayer.launcher.ui.thumbAtSwap
import net.seilent.funeplayer.launcher.ui.thumbsAtTurn
import net.seilent.funekit.screens.host.PageThumb
import net.seilent.funekit.screens.host.pageThumbAtSwap
import net.seilent.funekit.screens.host.pageThumbsAtTurn
import net.seilent.funekit.screens.settings.HeaderLook
import net.seilent.funekit.screens.settings.SettingsId
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funekit.screens.settings.SettingsPaint
import net.seilent.funekit.screens.settings.settingsChrome
import net.seilent.funekit.screens.settings.settingsDraw
import net.seilent.funeplayer.ui.settings.Clock
import net.seilent.funeplayer.ui.settings.MADE_OFF
import net.seilent.funeplayer.ui.settings.SettingsInfo
import net.seilent.funeplayer.ui.settings.settingRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Calendar
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.ceil
import kotlin.math.floor
import net.seilent.funekit.kit.Ink as KitInk
import net.seilent.funekit.kit.touch.Kind as TouchKind

private const val REVIEW = "#/funeplayer"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LauncherSheetTest {
    private val render = Render(File("build/sheets"))
    private val unitDensity = Density(1f)
    private val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
    private val measurer = TextMeasurer(fonts, unitDensity, LayoutDirection.Ltr)
    private val covers = Covers(RuntimeEnvironment.getApplication().resources)
    private val v1 = Dev("240x320", "funeOS V1 board", 240, 320, listOf(Nav.None))
    private val r1 = Dev("480x800", "funeOS R1 board", 480, 800, listOf(Nav.None))
    private val a105 = Dev("720x1280", "funeOS A105 board", 720, 1280, listOf(Nav.None))
    private val boardOf = mapOf(v1 to "v1", r1 to "r1", a105 to "a105")
    private val sizes = listOf(v1, r1, a105)
    private val accent = Accent.forHue(Accent.defaultHue)

    init {
        KitInk.scheme = Scheme.Dark
    }

    private val labels = listOf(
        "1Password", "Alarm", "Album Of The Year Collector Edition With A Long Name", "Browser", "Calendar", "Camera",
        "Mail", "Maps", "Music Store", "Notes", "Weather", "Zoo", "ヤマダ", "ラジオ", "漢字辞典",
    )
    private val apps = AppModel.sorted(labels.mapIndexed { i, l -> AppEntry("p$i", "p$i.Main", 0, l, 1, 100, i.toLong()) })
    private val rows = drawerRows(apps)

    private fun id(dev: Dev, page: String) = "${dev.id}-$page"

    private fun draw(dev: Dev, block: DrawScope.() -> Unit): Bitmap {
        val img = ImageBitmap(dev.w, dev.h)
        CanvasDrawScope().draw(unitDensity, LayoutDirection.Ltr, Canvas(img), Size(dev.w.toFloat(), dev.h.toFloat())) {
            drawRect(KitInk.bg)
            block()
        }
        return img.asAndroidBitmap()
    }

    private fun homeScale(dev: Dev) = scale(dev.window(Nav.None), Nav.None, Surface.Home)

    private fun pageScale(dev: Dev) = scale(dev.window(Nav.None), Nav.None, Surface.Page)

    private fun sub(s: Scale) = appsSub(appsNames(apps, RuntimeEnvironment.getApplication().packageName), appsSubMax64(s), subWidth64(measurer, fonts, s, unitDensity))

    private class Home(val bmp: Bitmap, val s: Scale, val rec: Regions)

    private fun home(dev: Dev, safe: Boolean): Home {
        val s = homeScale(dev)
        val keys = homeKeys(safe)
        val ink = homeInk(measurer, fonts, s, unitDensity, keys, homeSub(sub(s)))
        val geo = HomeGeo(s, keys.size)
        val menu = HomeMenu(keys.size)
        val bmp = draw(dev) { homeMenu(ink, menu, geo, menu.restAt(0L, false), null) }
        val rec = Regions(boardOf.getValue(dev), dev.w, dev.h, s, HOME_RULES).also { it.residualWhy = HOME_QUIET }
        val sp = s.stdPpu
        val x0 = pen64(Tok.homeTextX, sp)
        rec.word("home.watermark", ink.watermark, penPx(x0), px(geo.watermarkBaseline, sp).toFloat(), Roles.watermark.alpha)
        val c = Offset(px(Tok.homeRingX, sp).toFloat(), px(Tok.homeRingY, sp).toFloat())
        val d = px(Tok.homeRingSize, sp).toFloat()
        val ra = menu.ringAlpha(false, 0L)
        rec.ring("home.ring", c, d, ra)
        rec.glyphs("home.ring.glyph", listOf(Glyphs.play), c, (d.toInt() / HALF).toFloat(), ra, d, px(Tok.homeRingStroke, sp).toFloat())
        for (i in keys.indices) {
            val base = px(geo.baseline(i), sp).toFloat()
            rec.word("home.item$i", ink.names[i], penPx(x0), base, if (i == 0) Roles.homeItem.alpha else Tok.type_homeItem_alphaDim)
            rec.word("home.sub$i", ink.subs[i], penPx(x0 + pen64(Tok.homeSubtitleX, sp)), base + ink.subDrop(i), Roles.homeSubtitle.alpha)
        }
        return Home(bmp, s, rec)
    }

    private fun DrawScope.drawerPage(s: Scale, first: Int, now: Long) {
        pageGround(groundBands(size.height.toInt(), false), accent)
        val c = chromeOf(measurer, fonts, s, unitDensity, DRAWER, emptyList(), covers)
        val d = Drawer(s, c, DrawerState().also { it.reset(rows) })
        val g = d.geo
        var top = g.top
        var i = first
        while (i < rows.size && top < g.bottom) {
            val r: DrawerRow = rows[i]
            val k = i
            clipRect(0f, g.top.toFloat(), size.width, g.bottom.toFloat()) {
                translate(0f, top.toFloat()) { drawerRow(d, d.ink(measurer, fonts, unitDensity, r, false, covers), d.look(k, r.app != null, now), accent, false, null) }
            }
            top += g.pitch
            i++
        }
        d.thumbAt(rows.size, first * g.pitch)?.let { thumb(it, 1f) }
        chrome(c, now)
    }

    private fun drawerTile(folder: String, dev: Dev, first: Int, page: String, notes: List<String>, marks: (Scale) -> List<Mark>): Tile {
        val s = pageScale(dev)
        val bmp = draw(dev) { drawerPage(s, first, 0L) }
        return render.tile(folder, id(dev, page), dev.label, listOf(render.facts(dev, Nav.None, s)) + notes, bmp, marks(s), s.stdPpu)
    }

    private fun scrubMarks(s: Scale): List<Mark> {
        val top = px(s.board.page_contentTop, s.ppu)
        val bottom = px(s.stdContentBottom, s.stdPpu)
        val band = px(Tok.gesture_edgeRight, s.stdPpu).toFloat()
        val cap = Platform.exclusionCapPx(SHEET_DENSITY).toFloat()
        val z = Scrub.zone(s.widthPx.toFloat(), (bottom - top).toFloat(), band, cap)
        return listOf(
            Mark("scrub zone: gesture.edgeRight ${band.toInt()} px wide, at most 200 dp tall (${cap.toInt()} px at density $SHEET_DENSITY)", z.left.toInt(), top + z.top.toInt(), z.right.toInt(), top + z.bottom.toInt(), Tok.accent_h120),
            Mark("list box page.contentTop to the content bottom", 0, top, s.widthPx, bottom, Tok.color_pageHeader),
        )
    }

    @Test
    fun homeDrawerScrubAndSafeHomeSheets() {
        val f = FOLDER
        val homes = sizes.map { dev ->
            val h = home(dev, false)
            val paired = dev !== v1
            val name = if (paired) "${boardOf.getValue(dev)}-$HOME_KIND" else id(dev, "home")
            render.tile(f, name, dev.label, listOf(render.facts(dev, Nav.None, h.s), HOME_NOTE), h.bmp, emptyList(), h.s.stdPpu, if (paired) h.rec else null)
        }
        render.write(Sheet(f, "home", listOf("Home menu at rest, as funeOS home:full:off at 1000 ms (QUICKPLAY OFF, no now playing track, focus on music). The R1 and A105 tiles pair with funeOS home-full-off."), homes))

        val drawer = sizes.map { dev -> drawerTile(f, dev, 0, "drawer", listOf(DRAWER_NOTE)) { emptyList() } }
        render.write(Sheet(f, "drawer", listOf("FALLBACK: the app drawer on hub collection rows with letter dividers, as just opened (focus on the first app row, scroll thumb shown). No funeOS shot; not paired."), drawer))

        val m = drawerIndex(rows, (0 until Section.count).first { Section.letter(it) == "m" })
        val scrub = sizes.map { dev -> drawerTile(f, dev, m, "scrub-m", listOf(SCRUB_NOTE)) { scrubMarks(it) } }
        render.write(Sheet(f, "scrub", listOf("FALLBACK: the drawer after a right edge scrub to the letter m; the outlines are the caption layer only. No funeOS shot; not paired."), scrub))

        val navJump = listOf(r1, a105).map { dev ->
            val s = scale(dev.window(Nav.Buttons), Nav.Buttons, Surface.Page)
            val g = JumpGrid().also { it.open(drawerLetters(rows), 0, s.stdContentBottom) }
            fun style(r: Role) = roleStyle(r, s, unitDensity, KitInk.white, ppu = s.stdPpu)
            val ink = JumpInk(
                measurer.word("exit", Roles.jumpExit, style(Roles.jumpExit), fonts, unitDensity, null, s.board.fontHanMinPx),
                (0 until Section.count).map { measurer.word(Section.letter(it), Roles.jumpCell, style(Roles.jumpCell), fonts, unitDensity, covers, s.board.fontHanMinPx) },
            )
            val bmp = draw(dev) {
                drawerPage(s, 0, 0L)
                jumpGrid(g, ink, JumpCells(s), s, g.offset, 0L)
                navBand(s, NavGround(groundBands(dev.h, false), accent))
            }
            val b = navBand(s)
            val marks = listOf(Mark("nav band: navH ${b.h} px under Android's buttons, the page ground over the grid", b.x0, b.y0, b.x1, b.y1, Tok.accent_h120))
            render.tile(f, id(dev, "nav-jump"), dev.label, listOf(render.facts(dev, Nav.Buttons, s), NAV_JUMP_NOTE), bmp, marks, s.stdPpu)
        }
        render.write(Sheet(f, "navjump", listOf("NAV BAR ON: the drawer's jump grid with the nav band painted over it in the page ground, as funeOS overlay_band. funeOS has no jump grid shot with the nav bar on; not paired."), navJump))

        val safe = sizes.map { dev ->
            val h = home(dev, true)
            render.tile(f, id(dev, "safehome"), dev.label, listOf(render.facts(dev, Nav.None, h.s), SAFE_NOTE), h.bmp, emptyList(), h.s.stdPpu)
        }
        render.write(Sheet(f, "safehome", listOf("FALLBACK words: SafeHome adds the retry item, subtitle safe home, under settings."), safe))

        render.index(f, listOf(
            "# Launcher surfaces", "",
            "- `launcher/home.png`: home at rest at V1, R1 and A105; tiles `r1-$HOME_KIND`, `a105-$HOME_KIND` (with regions) pair with funeOS `home:full:off`",
            "- `launcher/drawer.png`: FALLBACK drawer, not paired",
            "- `launcher/scrub.png`: FALLBACK scrub to m with the zone outlined, not paired",
            "- `launcher/safehome.png`: FALLBACK retry item words, not paired",
            "- `launcher/navjump.png`: NAV BAR ON jump grid over the drawer with the nav band over it at R1 and A105, not paired (funeOS has no such shot)",
            "- `launcher/home-quickplay.png`: home with QUICKPLAY on (the peek) and off (none) at A105 and R1, not paired",
            "- these tiles draw no STATUS row, as funeOS draws it on now playing only; the status band is outside the ink band check",
        ))
    }

    private class StatusCase(val id: String, val note: String, val state: StatusState, val accentOff: Boolean = true)

    private fun clockAt(h: Int, m: Int, clock: Clock): String =
        clockText(Calendar.getInstance().apply { set(STATUS_YEAR, Calendar.NOVEMBER, STATUS_DAY, h, m, 0) }.timeInMillis, clock)

    private fun statusInk(s: Scale, box: StatusBox, st: StatusState): StatusInk {
        val line = statusLine(s, box)
        val style = roleStyle(Roles.time, s, unitDensity, KitInk.white, Tok.alpha_full).merge(Fonts.style(Roles.time, line.textPx, unitDensity, Roles.time.tracking * s.ppu))
        fun w(t: String) = measurer.word(t, Roles.time, style, fonts, unitDensity, null, s.board.fontHanMinPx)
        return StatusInk(st, StatusText(st.clock.takeIf { it.isNotEmpty() }?.let(::w), w("${st.battery}%").takeIf { st.battery >= 0 }, w("${st.volume}").takeIf { st.volume >= 0 }), line, s, box)
    }

    private fun statusTile(dev: Dev, c: StatusCase): Tile {
        val s = scale(dev.window(Nav.None), Nav.None, Surface.NowPlaying)
        val box = npStatus(s)
        val h = px(Tok.npStatusTop + Tok.npStatusHeight, s.ppu)
        val img = ImageBitmap(dev.w, h)
        CanvasDrawScope().draw(unitDensity, LayoutDirection.Ltr, Canvas(img), Size(dev.w.toFloat(), h.toFloat())) {
            drawRect(KitInk.bg)
            translate(s.left.toFloat(), 0f) { statusRow(statusInk(s, box, c.state), Accent.color(Accent.defaultHue, c.accentOff), c.accentOff, Tok.alpha_full) }
        }
        return render.tile(STATUS_FOLDER, "${dev.id}-np-${c.id}", "funeplayer ${dev.label}, now playing form", listOf(c.note), img.asAndroidBitmap(), emptyList(), s.stdPpu)
    }

    @Test
    fun statusSheets() {
        val evening = clockAt(STATUS_PM, STATUS_MIN, Clock.H24)
        val nine = clockAt(STATUS_PM, STATUS_MIN, Clock.H12)
        val late = clockAt(STATUS_NOON, STATUS_LATE, Clock.H12)
        val cases = listOf(
            StatusCase("24h", "CLOCK 24h at $evening, the battery glyph at 72", StatusState(evening, STATUS_BATTERY, false, Play.Playing, false, -1, -1)),
            StatusCase("12h", "CLOCK 12h at the same time, $nine, no am or pm", StatusState(nine, STATUS_BATTERY, false, Play.Playing, false, -1, -1)),
            StatusCase("12h-1259", "CLOCK 12h at 12:59, the widest 12h clock", StatusState(late, STATUS_BATTERY, false, Play.Playing, false, -1, -1)),
            StatusCase("clock-off", "CLOCK off with BATTERY PERCENT on and volume 100: the volume moves next to the play glyph", StatusState(clockAt(STATUS_PM, STATUS_MIN, Clock.Off), STATUS_FULL, true, Play.Playing, false, -1, STATUS_FULL)),
            StatusCase("percent", "BATTERY PERCENT on: 72% in the battery's place", StatusState(evening, STATUS_BATTERY, true, Play.Playing, false, -1, -1)),
            StatusCase("low-off", "a low battery under ACCENT OFF with BATTERY PERCENT off: 5% in the battery's place, white", StatusState(evening, STATUS_LOW, false, Play.Playing, false, -1, -1)),
            StatusCase("low-350", "a low battery at hue 350 with BATTERY PERCENT off: the battery glyph in the accent", StatusState(evening, STATUS_LOW, false, Play.Playing, false, -1, -1), false),
            StatusCase("low-percent-350", "a low battery at hue 350 with BATTERY PERCENT on: 5% in the accent", StatusState(evening, STATUS_LOW, true, Play.Playing, false, -1, -1), false),
            StatusCase("volume", "STATUS VOLUME on: the volume number and the speaker after the clock", StatusState(evening, STATUS_BATTERY, false, Play.Playing, false, -1, STATUS_VOLUME)),
            StatusCase("volume-0", "STATUS VOLUME on at volume 0, a muted stream", StatusState(evening, STATUS_BATTERY, false, Play.Playing, false, -1, 0)),
            StatusCase("12h-volume", "CLOCK 12h at $nine, the narrow 12h clock, beside volume 45", StatusState(nine, STATUS_BATTERY, false, Play.Playing, false, -1, STATUS_VOLUME)),
            StatusCase("every", "the widest row funeplayer draws: BATTERY PERCENT on at 100%, playing, CLOCK 12h at 12:59, volume 100, no Bluetooth or Wi-Fi (funeplayer draws neither); whether the row keeps the volume is read off the tile", StatusState(late, STATUS_FULL, true, Play.Playing, false, -1, STATUS_FULL)),
        )
        for (c in cases) {
            val tiles = listOf(a105, r1).map { dev -> statusTile(dev, c) }
            val look = if (c.accentOff) "ACCENT OFF" else "ACCENT hue ${Accent.defaultHue}"
            render.write(Sheet(STATUS_FOLDER, c.id, listOf("STATUS: ${c.note}. $look, review only, unpaired: the now playing form, the one funeOS draws, its 24h form in its np shots."), tiles))
        }
        render.index(STATUS_FOLDER, listOf(
            "# STATUS row forms", "",
            "- each sheet: A105 and R1, the now playing form, the band only",
            "- `24h.png`, `12h.png`, `12h-1259.png`: CLOCK 24h and 12h; 12h reads the hour 1 to 12 with no am or pm",
            "- `clock-off.png`: CLOCK off, the volume next to the play glyph",
            "- `percent.png`: BATTERY PERCENT on, the number in the battery's place",
            "- `low-off.png`, `low-350.png`, `low-percent-350.png`: a battery under 10: under ACCENT OFF its number, white, with BATTERY PERCENT off; at a hue the glyph, or with BATTERY PERCENT on the number, in the accent",
            "- `volume.png`, `volume-0.png`, `12h-volume.png`: STATUS VOLUME on, the number and the speaker after the clock, 45, 0 and beside the 12h clock",
            "- `every.png`: the widest row funeplayer draws; whether the row keeps the volume is read off the tile",
            "- unpaired, no regions",
        ))
    }

    private class QpScene(val kind: String, val note: String, val data: QpData, val pan: Float, val front: Boolean, val focus: Int, val before: QpData? = null)

    private fun phoneScale(dev: Dev, surface: Surface) = scale(dev.window(Phones.nav(dev)), Phones.nav(dev), surface)

    private fun phoneHome(dev: Dev): Pair<Bitmap, Scale> {
        val s = phoneScale(dev, Surface.Home)
        val keys = homeKeys(false)
        val ink = homeInk(measurer, fonts, s, unitDensity, keys, homeSub(sub(s)))
        val geo = HomeGeo(s, keys.size)
        val menu = HomeMenu(keys.size)
        return draw(dev) { homeMenu(ink, menu, geo, menu.restAt(0L, false), null) } to s
    }

    private fun phoneTile(file: String, option: String, dev: Dev, shot: Pair<Bitmap, Scale>, notes: List<String>, outlined: Boolean = false): Tile =
        render.tile(PHONE, file, option, Phones.facts(dev, shot.second) + notes, shot.first, if (outlined) Phones.marks(dev, shot.second) else emptyList(), Phones.sheetPpu(dev))

    private fun phoneDrawer(dev: Dev): Pair<Bitmap, Scale> {
        val s = phoneScale(dev, Surface.Page)
        return draw(dev) {
            drawerPage(s, 0, 0L)
            navBand(s, NavGround(groundBands(dev.h, false), accent))
        } to s
    }

    @Test
    fun phoneScaleSheets() {
        val p2160 = Phones.p2160Page
        val tiles = listOf(
            phoneTile("a105-home", "A105 home, fit base (today)", Phones.a105, phoneHome(Phones.a105), listOf(HOME_NOTE)),
            phoneTile("a105-drawer", "A105 drawer, fit base (today)", Phones.a105, phoneDrawer(Phones.a105), listOf(DRAWER_NOTE)),
            phoneTile("p2160-home", "Phone A home, fit base", p2160, phoneHome(p2160), listOf(HOME_NOTE)),
            phoneTile("p2160-drawer", "Phone A drawer, page base, gesture navigation", p2160, phoneDrawer(p2160), listOf(DRAWER_NOTE, PHONE_ICONS)),
            phoneTile("p2160-3button-drawer", "Phone A drawer, page base, 3 button navigation", Phones.p2160ButtonsPage, phoneDrawer(Phones.p2160ButtonsPage), listOf(PHONE_NAV, DRAWER_NOTE)),
            phoneTile("p2520-drawer", "Flip B main drawer, page base, with its cutout", Phones.p2520Page, phoneDrawer(Phones.p2520Page), listOf(DRAWER_NOTE)),
            phoneTile("p2400-drawer", "Phone C drawer, page base", Phones.p2400Page, phoneDrawer(Phones.p2400Page), listOf(DRAWER_NOTE)),
        )
        render.write(Sheet(PHONE, "home-drawer", listOf(PHONE_FORM, Phones.SAME_SIZE), tiles))
        val marks = listOf(
            phoneTile("p2160-drawer-marks", "Phone A drawer, page base, with every outline", p2160, phoneDrawer(p2160), listOf(DRAWER_NOTE), outlined = true),
        )
        render.write(Sheet(PHONE, "marks", listOf(Phones.MARKS, Phones.SAME_SIZE), marks))
        render.index(PHONE, listOf(
            "# Phone scale: home and drawer",
            "",
            "- $REVIEW/scale/$PHONE `$PHONE/home-drawer.png`: home at today's size and the drawer on the page base on Phone A in gesture and 3 button navigation, the drawer on the Flip B main (spec 397.3 ppi, its cutout outlined) and Phone C (spec 446.1 ppi, no bars or cutout drawn), beside the A105's at the same mm scale. $PHONE_FORM",
            "- where the system bands sit: $REVIEW/scale/$PHONE `$PHONE/marks.png`, the Phone A drawer on the page base with every outline and the funeOS 240 u line drawn; `home-drawer.png` draws none, its captions list the same outlines as text",
            "- clean tiles at device px: $REVIEW/scale/$PHONE/tiles",
            "- the STATUS row is not drawn in these tiles",
        ))
    }

    private fun qpItems(n: Int, kind: QpKind, art: Boolean, name: String = "Tile") =
        List(n) { QpItem(kind, it.toLong(), "$name ${it + 1}", if (art) ArtRef.Cover(it.toLong(), "cover") else null) }

    private val noArtPin = QpItem(QpKind.Album, BOX_ID, "unknown album", null)
    private val longPins = listOf(
        QpItem(QpKind.Artist, LONG_ARTIST, "An Artist Name Long Enough To Clip At The Right Edge", ArtRef.Cover(LONG_ARTIST, "cover")),
        QpItem(QpKind.Song, LONG_SONG, "0 Long Title That Runs Past The Right Edge Of Its Row", ArtRef.Cover(LONG_SONG, "cover")),
    )
    private val full = QpData(null, qpItems(PINS_FULL, QpKind.Album, true) + noArtPin, qpItems(PLAYS, QpKind.Song, true), qpItems(NEW, QpKind.Album, true))
    private val empty = QpData(null, emptyList(), emptyList(), qpItems(NEW, QpKind.Album, true))
    private val long = QpData(null, longPins, emptyList(), qpItems(NEW, QpKind.Album, true))
    private val many = QpData(null, qpItems(PINS_MANY, QpKind.Album, true), qpItems(PLAYS, QpKind.Song, true), qpItems(NEW, QpKind.Album, true))
    private val nowSong = QpItem(QpKind.Song, PLAYING_ID, "Playing Song", ArtRef.Cover(PLAYING_ID, "cover"))
    private val playing = full.copy(playing = nowSong)
    private val played = playing.copy(history = listOf(nowSong) + full.history)

    private fun at(ms: Float) = Curves.easeOut.at(ms / Tok.motion_quickplay)

    private val nowBox = QpItem(QpKind.Song, PLAYING_ID, "unknown album", null)

    private fun shownPick(l: QpLayout, match: (Int) -> Boolean): Int =
        (0 until l.count).firstOrNull { i -> l.rect(i, 0L).let { it.y1 > 0 && it.y0 < l.s.heightPx } && match(i) } ?: 0

    private val playingTile: (QpLayout) -> Int = { l -> shownPick(l) { l.tiles[it].section == QP_PLAYING } }

    private val rightTile: (QpLayout) -> Int = { l -> shownPick(l) { l.tiles[it].section != QP_PLAYING && l.rect(it, 0L).x1 == l.panelPx } }

    private val pressScenes = listOf(
        QpScene("qpplaying", "the full seed, a track played and paused at 500 ms, Quickplay in front by the peek tap at 1000 ms, the press on the Playing tile", played.copy(paused = true), 1f, true, 0) to playingTile,
        QpScene("qpplayingbox", "as qpplaying with a track of an album with no art, so the Playing tile is its box tile", full.copy(playing = nowBox, history = listOf(nowBox) + full.history, paused = true), 1f, true, 0) to playingTile,
        QpScene("quickplayr", "the full seed, Quickplay in front by the peek tap at 1000 ms, the press on the first tile whose right edge is the panel's, else on tile 0, as funeOS picks it (on the A105 tile 0)", full, 1f, true, 0) to rightTile,
    )

    private val scenes = listOf(
        QpScene("home", "funeOS home: empty seed, Quickplay on (peek), New holds the library's newest albums", empty, 0f, false, 0),
        QpScene("home-full", "funeOS home:full: three pins and the album pin with no cover (unknown album), ten plays, the newest albums", full, 0f, false, 0),
        QpScene("qp-150", "funeOS qp:150: a peek tap at 1000 ms, 150 ms into T6", full, at(QP_150), true, 0),
        QpScene("qp-1000", "funeOS qp:1000: Quickplay in front", full, 1f, true, 0),
        QpScene("qp-1000-empty", "funeOS qp:1000:empty: in front with no pins and no plays", empty, 1f, true, 0),
        QpScene("qp-1000-long", "funeOS qp:1000:long: the fixture artist and song with names over 40 characters pinned (two pins), no plays", long, 1f, true, 0),
        QpScene("qp-1000-many-20", "funeOS qp:1000:many:20: nine pins, then the focus 20 tiles on (knob steps in funeOS, set directly here) and scrolled into view", many, 1f, true, MANY_FOCUS),
        QpScene("qp-1000-full-0-play", "funeOS qp:1000:full:0:play: the full seed, a track played at 500 ms, so Playing appears and the focus moves by one onto the first pin, and the played track goes first in History; the peek tap at 1000 ms", played, 1f, true, 0, before = full),
        QpScene("qpx-200", "funeOS qpx:200: in front, a tap on the menu peek at 1800 ms, 200 ms into the return", full, 1f - at(QPX_200), false, 0),
        QpScene("qpx-1000", "funeOS qpx:1000: back on home", full, 0f, false, 0),
    )

    private val placeholder = KitInk.tile.copy(red = GRAY, green = GRAY, blue = GRAY)

    private fun gray(side: Int): ImageBitmap {
        val img = ImageBitmap(side, side)
        CanvasDrawScope().draw(unitDensity, LayoutDirection.Ltr, Canvas(img), Size(side.toFloat(), side.toFloat())) { drawRect(placeholder) }
        return img
    }

    private fun inkOf(w: Word, x: Float, base: Int): Edges =
        Edges(floor(x + w.inkLeft).toInt() - 1, floor(base + w.inkTop).toInt() - 1, ceil(x + w.inkRight).toInt() + 1, ceil(base + w.inkBottom).toInt() + 1)

    private fun qpRegions(rec: Regions, l: QpLayout, qink: QpInk, st: QuickplayState, boxes: QpBoxes, off: Long, t: Float, alpha: Float, clipW: Int, focused: Int, pressed: Int = -1) {
        val s = l.s
        val sp = s.stdPpu
        val k = Tok.qpPeekScale + (1 - Tok.qpPeekScale) * t
        val x = penPx(pen64(Tok.qpTextX, sp))
        val heads = (if (l.playing) listOf((if (l.paused) qink.paused else qink.now) to QP_PLAYING) else emptyList()) + qink.headers.indices.map { qink.headers[it] to it }
        val hints = if (l.q.counts[0] == 0) qink.hint else emptyList()
        val texts = heads.filter { it.first.inked }.map { (w, sec) -> inkOf(w, x, l.pxOf(l.sectionTop(sec) - off)) } +
            hints.indices.filter { hints[it].inked }.map { inkOf(hints[it], x, l.pxOf(l.hintTop(it) - off)) }
        val rects = (0 until l.count).map { l.rect(it, off) }
        val ring = if (focused >= 0) Rows.ringRects(rects[focused], px(Tok.focus_border, sp)) else emptyList()
        val home = listOf(projectedBounds(homeRingAt(s, 0f, t, 1), M3.scale(1 / k) * M3.translate(-(1 - t) * Tok.qpPeekX * sp, -(1 - t) * Tok.qpPeekY * sp), 0))
        rec.move((1 - t) * Tok.qpPeekX * sp, (1 - t) * Tok.qpPeekY * sp) {
            rec.zoom(k, 0f, 0f) {
                rec.fade(alpha) {
                    rec.clip(0f, 0f, clipW.toFloat(), s.heightPx.toFloat()) {
                        qpWordRecords(rec, l, qink, off)
                        for (i in 0 until l.count) {
                            val r = rects[i]
                            if (r.y0 >= s.heightPx || r.y1 <= 0) continue
                            if (!st.boxed(l.tiles[i].item.art, r.w)) {
                                val masks = rects.filterIndexed { j, _ -> j != i } + ring + texts + home
                                if (i == pressed) {
                                    rec.skip(QP_PRESSED) { rec.edges("qp.art$i", Kind.Art, r, placeholder, 1f) }
                                } else if (t >= 1f) {
                                    rec.edges("qp.art$i", Kind.Art, r, placeholder, 1f, masks, QP_ART)
                                } else {
                                    rec.skip(QP_SCALED) { rec.edges("qp.art$i", Kind.Art, r, placeholder, 1f) }
                                }
                                continue
                            }
                            val line = Tiles.line(r, sp)
                            val box = Edges(line.minOf { it.x0 }, line.minOf { it.y0 }, line.maxOf { it.x1 }, line.maxOf { it.y1 })
                            val inner = Tiles.inner(r, sp)
                            val captions = {
                                rec.edges("qp.box$i", Kind.Tile, box, KitInk.white, Tok.boxLineAlpha, rects.filterIndexed { j, _ -> j != i } + ring + texts + home)
                                boxes[i]?.let { b ->
                                    rec.clip(inner.x0.toFloat(), inner.y0.toFloat(), inner.x1.toFloat(), inner.y1.toFloat()) {
                                        b.lines.forEachIndexed { j, w ->
                                            val cx = b.x(w)
                                            rec.word("qp.box$i.caption$j", w, cx, Tiles.base(r, j, b.lines.size, l.caption, sp).toFloat(), l.caption.alpha)
                                        }
                                    }
                                }
                            }
                            if (i == pressed) rec.skip(QP_PRESSED) { captions() } else if (t >= 1f) captions() else rec.skip(QP_SCALED) { captions() }
                        }
                    }
                }
            }
        }
    }

    private class QpRig(val s: Scale, val ink: HomeInk, val geo: HomeGeo, val menu: HomeMenu, val l: QpLayout, val qink: QpInk, val boxes: QpBoxes, val st: QuickplayState, val touch: ListTouch, val off: Long)

    private fun qpRig(dev: Dev, sc: QpScene, waiting: Boolean = false): QpRig {
        val s = homeScale(dev)
        val keys = homeKeys(false)
        val ink = homeInk(measurer, fonts, s, unitDensity, keys, homeSub(sub(s)))
        val geo = HomeGeo(s, keys.size)
        val menu = HomeMenu(keys.size)
        val q = qpTiles(sc.data)
        val qink = qpInk(measurer, fonts, s, unitDensity)
        val l = QpLayout(s, q, qink.hint.size)
        val boxes = qpBoxes(measurer, fonts, l, unitDensity, covers)
        val st = QuickplayState().also {
            it.data = sc.data
            it.waiting = waiting
        }
        for (i in 0 until l.count) {
            val side = l.rect(i, 0L).w
            l.tiles[i].item.art?.let { st.putArt(it, side, gray(side)) }
        }
        st.focus = sc.focus
        var aim = 0L
        val asc = l.headerAsc()
        for (f in 1..sc.focus) aim = l.visible(f, aim, asc)
        sc.before?.let {
            st.build(QpLayout(s, qpTiles(it), qink.hint.size), 0L)
            st.build(l, 0L)
            aim = l.visible(st.focus, aim, asc)
        }
        st.rest(aim, l.pxOf(aim))
        val touch = ListTouch(TouchKind.Quickplay, LazyListState(0, l.pxOf(aim)), s, CoroutineScope(EmptyCoroutineContext))
        val off = qpOff(touch, st, l)
        return QpRig(s, ink, geo, menu, l, qink, boxes, st, touch, off)
    }

    private class QpPress(val end: Long, val pick: (QpLayout) -> Int)

    private fun qpTile(dev: Dev, sc: QpScene, waiting: Boolean = false, press: QpPress? = null): Home {
        val g = qpRig(dev, sc, waiting)
        val s = g.s
        val ink = g.ink
        val geo = g.geo
        val menu = g.menu
        val l = g.l
        val qink = g.qink
        val boxes = g.boxes
        val st = g.st
        val touch = g.touch
        val off = g.off
        val sp = s.stdPpu
        val rest = sc.pan == 0f && !sc.front
        val front = sc.pan >= 1f
        val alpha = qpAlpha(sc.pan, 1f)
        val pressed = press?.pick?.invoke(l) ?: -1
        if (press != null) st.down(pressed, PRESS_AT)
        val now = if (press != null) PRESS_AT + press.end else 0L
        val bmp = draw(dev) {
            if (rest) {
                qpPanel(l, qink, st, boxes, 0f, alpha, false, st.look(l, now), off)
                homeMenu(ink, menu, geo, menu.restAt(0L, false), null)
            } else {
                homeT6(ink, menu, geo, sc.pan, false, 0L, 0f, panMenuLook(sc.pan))
                if (sc.front) {
                    homeT6(ink, menu, geo, sc.pan, false, 0L, 0f, panRingLook(menu.peek(0L)))
                    qpRingCut(l, qink, st, boxes, st.look(l, now), sc.front, QpPan().also { it.snap(l, off, st.waiting) }.tiles, geo, sc.pan, 0f, off)
                }
                if (front) qpFront(l, qink, st, boxes, touch, st.look(l, now)) else qpPanel(l, qink, st, boxes, sc.pan, alpha, sc.front, st.look(l, now), off)
                if (!sc.front) homeT6(ink, menu, geo, sc.pan, false, 0L, 0f, panRingLook(menu.peek(0L)))
            }
        }
        val rec = Regions(boardOf.getValue(dev), dev.w, dev.h, s, QP_RULES).also { it.residualWhy = QP_QUIET }
        if (rest) {
            val c = Offset(px(Tok.homeRingX, sp).toFloat(), px(Tok.homeRingY, sp).toFloat())
            val d = px(Tok.homeRingSize, sp).toFloat()
            val ra = menu.ringAlpha(false, 0L)
            rec.ring("home.ring", c, d, ra)
            rec.glyphs("home.ring.glyph", listOf(Glyphs.play), c, (d.toInt() / HALF).toFloat(), ra, d, px(Tok.homeRingStroke, sp).toFloat())
        }
        val t = if (rest) 0f else sc.pan
        val active = sc.front && l.count > 0
        qpRegions(rec, l, qink, st, boxes, off, t, alpha, if (front && !rest) s.widthPx else l.panelPx, if (active) st.focus else -1, pressed)
        if (pressed >= 0) {
            val look = st.look(l, now)
            val level = if (look.ring[pressed] > 0f) look.lit[pressed] else 0f
            val r = l.rect(pressed, off)
            val reach = tileGlowReach(s)
            if (level > 0f) rec.add("qp.glow$pressed", Kind.Glow, Box((r.x0 - reach).toFloat(), (r.y0 - reach).toFloat(), (r.x1 + reach).toFloat(), (r.y1 + reach).toFloat()), KitInk.white, s.board.tileGlowAlpha * level)
        }
        if (active && st.keyFocus) {
            val r = l.rect(st.focus, off)
            val b = px(Tok.focus_border, sp)
            val k = Tok.qpPeekScale + (1 - Tok.qpPeekScale) * sc.pan
            val tx = (1 - sc.pan) * Tok.qpPeekX * sp
            val ty = (1 - sc.pan) * Tok.qpPeekY * sp
            rec.move(tx, ty) {
                rec.zoom(k, 0f, 0f) {
                    val others = (0 until l.count).filter { it != st.focus }.map { l.rect(it, off) }
                    rec.edges("qp.focus", Kind.Tile, Edges(r.x0 - b, r.y0 - b, r.x1 + b, r.y1 + b), KitInk.white, alpha, others)
                }
            }
        }
        return Home(bmp, s, rec)
    }

    private class Motion(val id: String, val dev: Dev)

    private val motions = listOf(
        Motion("720x1280", a105),
        Motion("1080x2160-403", Dev("1080x2160", "1080 x 2160 at 403.2 ppi", 1080, 2160, listOf(Nav.None), dpi = Dpi(403.2f, 403.2f, 480, 1080, 2160, 1, 1080, 2160))),
        Motion("1080x2520-397", Dev("1080x2520", "1080 x 2520 at 397.3 ppi", 1080, 2520, listOf(Nav.None), dpi = Dpi(397.3f, 397.3f, 480, 1080, 2520, 1, 1080, 2520))),
    )

    private fun drawerMotion(m: Motion, case: String, kind: MoveKind): Int {
        val dev = m.dev
        val hs = homeScale(dev)
        val ps = pageScale(dev)
        val keys = homeKeys(false)
        val ink = homeInk(measurer, fonts, hs, unitDensity, keys, homeSub(sub(hs)))
        val qink = qpInk(measurer, fonts, hs, unitDensity)
        val l = QpLayout(hs, qpTiles(empty), qink.hint.size)
        val st = QuickplayState().also { it.data = empty }
        for (i in 0 until l.count) {
            val side = l.rect(i, 0L).w
            l.tiles[i].item.art?.let { st.putArt(it, side, gray(side)) }
        }
        val scope = CoroutineScope(EmptyCoroutineContext)
        val home = LauncherHomePaint(HomeGeo(hs, keys.size), ink, HomeMenu(keys.size), false, l, qink, st, qpBoxes(measurer, fonts, l, unitDensity, covers), ListTouch(TouchKind.Quickplay, LazyListState(), hs, scope))
        val c = chromeOf(measurer, fonts, ps, unitDensity, DRAWER, emptyList(), covers)
        val d = Drawer(ps, c, DrawerState().also { it.reset(rows) })
        val touch = ListTouch(TouchKind.List, LazyListState(), ps, scope, RowTrack(d.geo.pitch, d.geo.bottom - d.geo.top))
        val page = DrawerPagePaint(d, rows, touch, groundBands(ps.heightPx, true), accent, true, { d.ink(measurer, fonts, unitDensity, it, true, covers) }, keys.indexOf(HomeKey.Apps))
        val sides = launcherSides(hs, ps, home, { 0f }, page)
        val move = PageMove()
        val paint = MovePaint(move)
        val stack = PageStack<Screen>(
            sides.forms,
            { PageKind.Plain },
            move = move,
            started = { t -> thumbsAtTurn(t, d, rows.size, touch.px) {} },
            swapped = { top, at -> thumbAtSwap(top, at, d) {} },
        ) { t -> paint.ends(t, sides.home(), sides.side(t.from), sides.side(t.to), sides.forms) }
        if (kind == MoveKind.T4h || kind == MoveKind.T4n) {
            d.fade.track(d.thumbAt(rows.size, 0) != null, false, OPEN_AT)
            d.fade.show(OPEN_SWAP)
            stack.pages.add(Screen.Drawer)
            stack.pop(kind)
        } else {
            stack.push(Screen.Drawer, kind)
        }
        stack.frame(0L)
        val dir = File(render.root, "$MOTION/${m.id}/$case")
        dir.deleteRecursively()
        dir.mkdirs()
        val names = (0 until SERIES).map { i ->
            val t = (i * SECOND + SERIES_OFF) / FPS
            val bmp = draw(dev) { with(paint) { drawMove(t, null) } }
            val f = "f%04d.png".format(i)
            File(dir, f).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, Render.PNG_QUALITY, it) }
            bmp.recycle()
            f
        }
        File(dir, "anim.json").writeText("{\"fps\": $FPS, \"frames\": [" + names.joinToString(", ") { "\"$it\"" } + "]}\n")
        return names.size
    }

    @Test
    fun drawerMotionFrames() {
        val cases = listOf("drawer-open" to MoveKind.T2, "drawer-swipe" to MoveKind.T2w, "drawer-close" to MoveKind.T4h, "drawer-home" to MoveKind.T4n)
        for (m in motions) for ((case, kind) in cases) drawerMotion(m, case, kind)
        render.index(MOTION, listOf(
            "# Drawer motion frames", "",
            "- ${SERIES} frames per case at `(i x 1000 + 30) / 60` ms for i 0 to ${SERIES - 1}, $FPS fps, through `launcherSides` and `MovePaint` with the home and page scales, ACCENT OFF, home unscrolled, the drawer at its first row, no STATUS row",
            "- `drawer-open`: T2 from the `apps` item; `drawer-swipe`: T2w, the committed swipe from home; `drawer-close`: T4h; `drawer-home`: T4n",
            "- the page thumb as the launcher draws it: tracked at the turn start and frozen there in the move layers; the close cases take the open before them, the fade tracked at ${OPEN_AT} ms and shown at ${OPEN_SWAP} ms",
            "- windows: " + motions.joinToString(", ") { "`${it.id}` (${it.dev.label})" },
            "- unpaired, no regions",
        ))
    }

    private fun settingsMotion(m: Motion, case: String, kind: MoveKind): Int {
        val dev = m.dev
        val hs = homeScale(dev)
        val ps = pageScale(dev)
        val keys = homeKeys(false)
        val ink = homeInk(measurer, fonts, hs, unitDensity, keys, homeSub(sub(hs)))
        val qink = qpInk(measurer, fonts, hs, unitDensity)
        val l = QpLayout(hs, qpTiles(empty), qink.hint.size)
        val st = QuickplayState().also { it.data = empty }
        for (i in 0 until l.count) {
            val side = l.rect(i, 0L).w
            l.tiles[i].item.art?.let { st.putArt(it, side, gray(side)) }
        }
        val scope = CoroutineScope(EmptyCoroutineContext)
        val home = LauncherHomePaint(HomeGeo(hs, keys.size), ink, HomeMenu(keys.size), false, l, qink, st, qpBoxes(measurer, fonts, l, unitDensity, covers), ListTouch(TouchKind.Quickplay, LazyListState(), hs, scope))
        val model = SettingsModel(SETTINGS_ENTRY, SettingsId(SETTINGS_HEADER)).also { it.pivots = settingRows(SETTINGS_INFO) }
        val sd = settingsDraw(model, ps, measurer, fonts, unitDensity, covers, accent, true)
        val chrome = settingsChrome(chromeOf(measurer, fonts, ps, unitDensity, SETTINGS_HEADER, model.names, covers), HeaderLook.Settings)
        val page = SettingsPaint(sd, chrome, keys.indexOf(HomeKey.Settings), groundBands(ps.heightPx, true), accent)
        val screen = Screen.Settings(SETTINGS_ENTRY)
        val sides = launcherSides(hs, ps, home, { 0f }, null, settings = { page })
        val move = PageMove()
        val paint = MovePaint(move)
        val stack = PageStack<Screen>(
            sides.forms,
            { PageKind.Hub },
            move = move,
            started = { t -> pageThumbsAtTurn(t) { sc -> PageThumb(model.fade, sd.thumbAt(model.pivot, model.pane.px) != null, model::poke).takeIf { sc is Screen.Settings } } },
            swapped = { top, at -> pageThumbAtSwap(top, at) { sc -> PageThumb(model.fade, sd.thumbAt(model.pivot, model.pane.px) != null, model::poke).takeIf { sc is Screen.Settings } } },
        ) { t -> paint.ends(t, sides.home(), sides.side(t.from), sides.side(t.to), sides.forms) }
        if (kind == MoveKind.T4h) {
            model.fade.track(sd.thumbAt(model.pivot, 0) != null, false, OPEN_AT)
            model.fade.show(OPEN_SWAP)
            stack.pages.add(screen)
            stack.pop(kind)
        } else {
            stack.push(screen, kind)
        }
        stack.frame(0L)
        val dir = File(render.root, "$MOTION/${m.id}/$case")
        dir.deleteRecursively()
        dir.mkdirs()
        val names = (0 until SERIES).map { i ->
            val t = (i * SECOND + SERIES_OFF) / FPS
            val bmp = draw(dev) { with(paint) { drawMove(t, null) } }
            val f = "f%04d.png".format(i)
            File(dir, f).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, Render.PNG_QUALITY, it) }
            bmp.recycle()
            f
        }
        File(dir, "anim.json").writeText("{\"fps\": $FPS, \"frames\": [" + names.joinToString(", ") { "\"$it\"" } + "]}\n")
        return names.size
    }

    @Test
    fun settingsMotionFrames() {
        val cases = listOf("settings-open" to MoveKind.T2, "settings-close" to MoveKind.T4h)
        for (m in motions) for ((case, kind) in cases) settingsMotion(m, case, kind)
        render.index("$MOTION/settings", listOf(
            "# Settings motion frames", "",
            "- ${SERIES} frames per case at `(i x 1000 + 30) / 60` ms for i 0 to ${SERIES - 1}, $FPS fps, in `$MOTION/<window>/settings-open` and `settings-close`, through `launcherSides` and `MovePaint` with the home and page scales, ACCENT OFF, the library pivot at its first row, no STATUS row",
            "- `settings-open`: T2 from the home `settings` item; `settings-close`: T4h back to it, the fade tracked at ${OPEN_AT} ms and shown at ${OPEN_SWAP} ms as an open before it",
            "- funeOS v0.4.5 closes its settings page with T4h back to its home `settings` item (player/ui/app.cpp:7155)",
            "- windows: " + motions.joinToString(", ") { "`${it.id}` (${it.dev.label})" },
            "- unpaired, no regions",
        ))
    }

    @Test
    fun theHomeRingIsCutUnderTheHollowBoxTileInFront() {
        val h = qpTile(a105, scenes.first { it.kind == FRONT_KIND })
        val bg = Color(Tok.color_bg).toArgb()
        for (x in listOf(CUT_X0, CUT_X1)) for (y in CUT_Y0..CUT_Y1) assertEquals("box3 hollow at ($x, $y)", bg, h.bmp.getPixel(x, y))
    }

    private fun hollow(b: Bitmap): List<Pair<Int, Int>> = listOf(CUT_X0, CUT_X1).flatMap { x -> (CUT_Y0..CUT_Y1).map { y -> x to y } }.filter { (x, y) -> b.getPixel(x, y) != Color(Tok.color_bg).toArgb() }

    private fun panOver(g: QpRig, pan: QpPan, now: Long): Bitmap = draw(a105) {
        val p = pan.at(now)
        homeT6(g.ink, g.menu, g.geo, p, false, now, 0f, panMenuLook(p))
        qpPanel(g.l, g.qink, g.st, g.boxes, p, qpAlpha(p, g.menu.peek(now)), pan.active, g.st.look(g.l, now), g.off)
        homeT6(g.ink, g.menu, g.geo, p, false, now, 0f, panRingLook(g.menu.peek(now)))
    }

    private fun panUnder(g: QpRig, pan: QpPan, now: Long): Bitmap = draw(a105) {
        val p = pan.at(now)
        val look = g.st.look(g.l, now)
        homeT6(g.ink, g.menu, g.geo, p, false, now, 0f, panMenuLook(p))
        homeT6(g.ink, g.menu, g.geo, p, false, now, 0f, panRingLook(g.menu.peek(now)))
        qpRingCut(g.l, g.qink, g.st, g.boxes, look, pan.active, pan.tiles, g.geo, p, 0f, g.off)
        qpPanel(g.l, g.qink, g.st, g.boxes, p, qpAlpha(p, g.menu.peek(now)), pan.active, look, g.off)
    }

    private fun panDrawn(g: QpRig, pan: QpPan, now: Long, live: QpRig = g): Bitmap = draw(a105) {
        panFrame(g.ink, g.menu, g.geo, pan, now, false, 0f, live.l, live.qink, live.st, live.boxes, live.off)
    }

    @Test
    fun theFirstFrameOfABackPanDrawsTheRingUnderTheTilesWithTheCut() {
        val g = qpRig(a105, scenes.first { it.kind == FRONT_KIND })
        val pan = QpPan()
        pan.show(false, 0L)
        pan.snap(g.l, g.off, g.st.waiting)
        assertEquals("premise: the back pan starts in front", 1f, pan.at(0L), 0f)
        assertTrue("premise: the ring drawn over the panel shows in the box3 hollow", hollow(panOver(g, pan, 0L)).isNotEmpty())
        assertEquals("the first back pan frame draws the ring under the panel, color.bg in the box3 hollow", emptyList<Pair<Int, Int>>(), hollow(panDrawn(g, pan, 0L)))
    }

    @Test
    fun aBackPanAfterItsFirstMoveDrawsTheRingOverThePanel() {
        val g = qpRig(a105, scenes.first { it.kind == FRONT_KIND })
        val pan = QpPan()
        pan.show(false, 0L)
        pan.snap(g.l, g.off, g.st.waiting)
        assertEquals("premise: the back pan starts in front", 1f, pan.at(0L), 0f)
        assertTrue("the first back pan frame draws the ring under the panel", panDrawn(g, pan, 0L).sameAs(panUnder(g, pan, 0L)))
        assertTrue("premise: the back pan has left the front at $FRAME_MS ms", pan.at(FRAME_MS) < 1f)
        val over = panOver(g, pan, FRAME_MS)
        assertTrue("premise: the ring over the panel differs from the ring under it at $FRAME_MS ms", !over.sameAs(panUnder(g, pan, FRAME_MS)))
        assertTrue("the back pan after its first move draws the ring over the panel", panDrawn(g, pan, FRAME_MS).sameAs(over))
    }

    @Test
    fun aDragFromHomeThatSlidesBackKeepsTheRingUnderThePanelWithTheCut() {
        val g = qpRig(a105, scenes.first { it.kind == FRONT_KIND })
        val sp = g.s.stdPpu
        val pan = QpPan()
        pan.begin(0f)
        pan.snap(g.l, g.off, g.st.waiting)
        pan.drag(Tok.motion_quickplayMenuX * sp, sp)
        pan.end(false, 0L)
        assertEquals("premise: the release starts at the drag's end", 1f, pan.at(0L), 0f)
        assertTrue("premise: the ring drawn over the panel shows in the box3 hollow", hollow(panOver(g, pan, 0L)).isNotEmpty())
        assertEquals("the release frame draws color.bg in the box3 hollow", emptyList<Pair<Int, Int>>(), hollow(panDrawn(g, pan, 0L)))
        var t = 0L
        while (t <= Tok.motion_quickplay.toLong() + FRAME_MS) {
            assertTrue("the frame at $t ms draws the ring under the panel with the cut", panDrawn(g, pan, t).sameAs(panUnder(g, pan, t)))
            t += FRAME_MS
        }
        assertEquals("premise: the pan slid back home", 0f, pan.at(t), 0f)
        assertTrue("premise: the pan stays the one toward the front", pan.active)
    }

    @Test
    fun aRebuildDuringThePanKeepsTheCutOnTheTilesShownAtItsStart() {
        val g = qpRig(a105, scenes.first { it.kind == FRONT_KIND })
        val e = qpRig(a105, QpScene(FRONT_KIND, "", QpData.EMPTY, 1f, true, 0), waiting = true)
        val pan = QpPan()
        pan.show(false, 0L)
        pan.snap(g.l, g.off, g.st.waiting)
        assertEquals("premise: the rebuilt layout holds no tile", 0, e.l.count)
        assertTrue("premise: the ring drawn over the panel shows in the box3 hollow", hollow(panOver(g, pan, 0L)).isNotEmpty())
        assertEquals("the cut keeps box3, shown at the pan start, color.bg in its hollow", emptyList<Pair<Int, Int>>(), hollow(panDrawn(g, pan, 0L, e)))
    }

    @Test
    fun quickplayRowHomeSheet() {
        val on = scenes.first { it.kind == HOME_ON_KIND }
        val tiles = listOf(a105, r1).flatMap { dev ->
            val q = qpTile(dev, on)
            val h = home(dev, false)
            listOf(
                render.tile(FOLDER, "${dev.id}-home-quickplay-on", "funeplayer ${dev.label}, QUICKPLAY on", listOf(render.facts(dev, Nav.None, q.s), "the peek beside the menu"), q.bmp, emptyList(), q.s.stdPpu),
                render.tile(FOLDER, "${dev.id}-home-quickplay-off", "funeplayer ${dev.label}, QUICKPLAY off", listOf(render.facts(dev, Nav.None, h.s), "no peek"), h.bmp, emptyList(), h.s.stdPpu),
            )
        }
        render.write(Sheet(FOLDER, "home-quickplay", listOf("Home with QUICKPLAY on and off: on draws the peek, off draws none (funeOS app.cpp:25906 and :25917-25918 at v0.4.5). Review only, unpaired, no regions."), tiles))
    }

    @Test
    fun quickplaySheets() {
        val f = QP_FOLDER
        for (sc in scenes) {
            val tiles = listOf(r1, a105).map { dev ->
                val h = qpTile(dev, sc)
                render.tile(f, "${boardOf.getValue(dev)}-${sc.kind}", dev.label, listOf(render.facts(dev, Nav.None, h.s), sc.note), h.bmp, emptyList(), h.s.stdPpu, h.rec)
            }
            render.write(Sheet(f, sc.kind, listOf("Quickplay: ${sc.note}. Tile art is a flat placeholder, so art regions gate their edges only."), tiles))
        }
        val wait = QpScene(WAITING_KIND, WAITING_NOTE, QpData.EMPTY, 1f, true, 0)
        val waits = listOf(r1, a105).map { dev ->
            val w = qpTile(dev, wait, waiting = true)
            render.tile(f, "${boardOf.getValue(dev)}-${wait.kind}", dev.label, listOf(render.facts(dev, Nav.None, w.s), wait.note), w.bmp, emptyList(), w.s.stdPpu)
        }
        render.write(Sheet(f, wait.kind, listOf("Quickplay: ${wait.note}. Unpaired, no regions."), waits))
        val press = listOf(r1, a105).flatMap { dev ->
            pressScenes.flatMap { (sc, pick) ->
                listOf("down" to DOWN_END, "held" to HELD_END).map { (phase, end) ->
                    val h = qpTile(dev, sc, press = QpPress(end, pick))
                    val note = "as funeOS rowpress:0:${sc.kind}:$phase: ${sc.note}; the down at $PRESS_AT, shot at ${PRESS_AT + end}"
                    render.tile(f, "${boardOf.getValue(dev)}-rowpress-0-${sc.kind}-$phase", dev.label, listOf(render.facts(dev, Nav.None, h.s), note), h.bmp, emptyList(), h.s.stdPpu, h.rec)
                }
            }
        }
        render.write(Sheet(f, "rowpress", listOf("Quickplay in front with a tile pressed: the kit's tile press glow beside funeOS rowpress-0-qpplaying, -qpplayingbox and -quickplayr, down and held."), press))
        render.index(f, listOf(
            "# Quickplay", "",
            "- one sheet per funeOS kind (R1 and A105 tiles named `<board>-<kind>` with regions): " + scenes.joinToString(", ") { "`${it.kind}`" },
            "- `$WAITING_KIND`: $WAITING_NOTE (R1 and A105, unpaired, no regions)",
            "- `rowpress.png`: R1 and A105 tiles `<board>-rowpress-0-<item>-<phase>` with regions, the press on the Playing tile (`qpplaying`), the Playing box tile (`qpplayingbox`) and the tile funeOS's `quickplayr` picks (the first whose right edge is the panel's, else tile 0), `down` and `held`; the glow region is masked as the press glow, the tiles around it gate their edges",
            "- front scenes draw through `qpFront` (the QuickplayFront canvas draw) over a list state at the scene's offset; the others through `qpPanel` at the peek or T6 projection",
            "- gated: the home ring and its glyph at rest, the focus border in front and over T6, the art tiles in front on their edges only (the peak off: a flat placeholder against the funeOS fixture covers), the box tile of the album pin with no cover in `qp-1000`; headers, hint lines and box captions are recorded as text (reported); tiles under the peek and T6 scale are recorded and excluded; the turned menu is not recorded",
        ))
    }

    companion object {
        private const val FOLDER = "launcher"
        private const val MOTION = "launcher/motion"
        private const val SERIES = 55
        private const val SETTINGS_ENTRY = 0L
        private const val SETTINGS_HEADER = "settings"
        private val SETTINGS_INFO = SettingsInfo(songs = 1291, version = "0.1.0", homeHeld = true, homeOffered = true, madeUp = MADE_OFF)
        private const val OPEN_AT = -2000L
        private const val OPEN_SWAP = -1700L
        private const val SECOND = 1000L
        private const val SERIES_OFF = 30L
        private const val FPS = 60L
        private const val QP_FOLDER = "quickplay"
        private const val HOME_ON_KIND = "home-full"
        private const val STATUS_FOLDER = "launcher/status"
        private const val STATUS_YEAR = 2026
        private const val STATUS_DAY = 10
        private const val STATUS_PM = 21
        private const val STATUS_NOON = 12
        private const val STATUS_MIN = 40
        private const val STATUS_LATE = 59
        private const val STATUS_BATTERY = 72
        private const val STATUS_LOW = 5
        private const val STATUS_VOLUME = 45
        private const val STATUS_FULL = 100
        private const val FRONT_KIND = "qp-1000"
        private const val CUT_X0 = 520
        private const val CUT_X1 = 535
        private const val CUT_Y0 = 540
        private const val CUT_Y1 = 543
        private const val FRAME_MS = 16L
        private const val WAITING_KIND = "qp-1000-waiting"
        private const val WAITING_NOTE = "in front while the library loads: the headers only, no hint and no tiles, as funeOS v0.4.5 quickplay.cpp:484 and :500 while waiting"
        private const val PLAYING_ID = 903L
        private const val PRESS_AT = 2600L
        private const val DOWN_END = 50L
        private const val HELD_END = 150L
        private const val PINS_FULL = 3
        private const val PINS_MANY = 9
        private const val PLAYS = 10
        private const val NEW = 12
        private const val MANY_FOCUS = 20
        private const val BOX_ID = 900L
        private const val LONG_ARTIST = 901L
        private const val LONG_SONG = 902L
        private const val QP_150 = 150f
        private const val QPX_200 = 200f
        private const val GRAY = 0.5f
        private const val QP_ART = "funeplayer draws a flat placeholder where funeOS draws its fixture covers, so the art tile gates its edges only"
        private const val QP_PRESSED = "the pressed tile lies inside its press glow window, which the band check masks, so its own edges are not measured"
        private const val QP_SCALED = "the panel is scaled by the peek or T6 projection; tiles gate only on the unscaled front"
        private const val QP_TEXT = "funeOS fixture names, covers and its own home items differ from the funeplayer placeholders"
        private const val QP_QUIET = "funeOS draws its fixture covers, tile captions and home items, which funeplayer draws with placeholders"
        private val QP_RULES = listOf("home.item" to QP_TEXT, "home.sub" to QP_TEXT, "home.watermark" to QP_TEXT)
        private const val HALF = 2
        private const val PHONE = "phonescale-signoff/launcher"
        private const val PHONE_FORM = "Home stays at today's size; the drawer takes the A105's physical size and fills the width and height."
        private const val PHONE_ICONS = "the icon box is rowPlayRing at the page base's px"
        private const val PHONE_NAV = "NAV BAR ON: the rows end and the nav band starts at Android's bar top, 2028 px on both bases"
        private const val SHEET_DENSITY = 1f
        private const val HOME_KIND = "home-full-off"
        private const val HOME_DIFF = "funeplayer's home items differ from funeOS's (music, bluetooth, playlists, history, apps, settings), so the later items, their subtitles and the watermark sit elsewhere"
        private val HOME_RULES = listOf(
            "home.item1" to HOME_DIFF, "home.item2" to HOME_DIFF, "home.item3" to HOME_DIFF, "home.item4" to HOME_DIFF,
            "home.sub1" to HOME_DIFF, "home.sub2" to HOME_DIFF, "home.sub3" to HOME_DIFF, "home.sub4" to HOME_DIFF,
            "home.watermark" to HOME_DIFF,
        )
        private const val HOME_QUIET = "funeOS draws its own six home items and their subtitles, which funeplayer does not"
        private const val HOME_NOTE = "QUICKPLAY OFF form (no peek), ring unlit (alpha.mid, nothing loaded), focus on music, the STATUS row not drawn"
        private const val DRAWER_NOTE = "icons drawn as the missing art tile (color.tile); rows from page.contentTop; letter tiles and icons in one rowPlayRing box at hubEdge, each name tileLGutter after its icon with its cap band centred on it (capHeight); dividers take no focus"
        private const val NAV_JUMP_NOTE = "3 button navigation, NAV BAR ON: the grid ends at the nav band top, the band repaints the page ground over the grid (funeOS ui/app.cpp overlay_band, paint_band)"
        private const val SCRUB_NOTE = "a bucket scrolls the divider of the nearest present letter to the top; the scrub draws nothing itself"
        private const val SAFE_NOTE = "items music playlists history apps settings retry; the retry words are FALLBACK"
    }
}
