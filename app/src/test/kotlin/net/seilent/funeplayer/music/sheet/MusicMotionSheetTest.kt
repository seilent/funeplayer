package net.seilent.funeplayer.music.sheet

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Nav
import net.seilent.funekit.Role
import net.seilent.funekit.Roles
import net.seilent.funekit.api.Kind
import net.seilent.funekit.core.Section
import net.seilent.funekit.gen.Glyphs
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.gen.TokBoard
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.JumpCells
import net.seilent.funekit.kit.JumpGrid
import net.seilent.funekit.kit.JumpInk
import net.seilent.funekit.kit.MenuForm
import net.seilent.funekit.kit.Scheme
import net.seilent.funekit.kit.ThumbFade
import net.seilent.funekit.kit.Word
import net.seilent.funekit.kit.chrome
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.glyph
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.jumpGrid
import net.seilent.funekit.kit.motion.MoveForms
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.motion.Overlay
import net.seilent.funekit.kit.motion.PageMove
import net.seilent.funekit.kit.pageGround
import net.seilent.funekit.kit.pen64
import net.seilent.funekit.kit.penPx
import net.seilent.funekit.kit.ring
import net.seilent.funekit.kit.roleStyle
import net.seilent.funekit.kit.stack.DrawRecord
import net.seilent.funekit.kit.stack.HomeMove
import net.seilent.funekit.kit.stack.HomePaint
import net.seilent.funekit.kit.stack.MovePaint
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PagePaint
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.kit.stack.layer
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.kit.thumb
import net.seilent.funekit.kit.word
import net.seilent.funekit.px
import net.seilent.funekit.screens.music.overlay.sheetWords
import net.seilent.funekit.screens.music.sheet.HubRegions
import net.seilent.funekit.screens.music.sheet.KNOBS_AT
import net.seilent.funekit.screens.music.sheet.MusicScenes
import net.seilent.funekit.screens.music.sheet.OLD_SONG_ITEMS
import net.seilent.funekit.screens.music.sheet.QueueRig
import net.seilent.funekit.screens.music.sheet.goes
import net.seilent.funekit.screens.music.sheet.hubShot
import net.seilent.funekit.screens.music.sheet.menuShot
import net.seilent.funekit.screens.music.sheet.overPage
import net.seilent.funekit.sheet.Regions
import net.seilent.funekit.sheet.Sheet
import net.seilent.funekit.sheet.Tile
import net.seilent.funeplayer.launcher.ui.Drawer
import net.seilent.funeplayer.launcher.ui.DrawerState
import net.seilent.funeplayer.launcher.ui.Screen
import net.seilent.funeplayer.launcher.ui.homeKeys
import net.seilent.funeplayer.launcher.ui.launcherSides
import net.seilent.funeplayer.launcher.ui.thumbAtSwap
import net.seilent.funeplayer.launcher.ui.thumbsAtTurn
import net.seilent.funekit.screens.host.MusicChromes
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.host.MusicEnv
import net.seilent.funekit.screens.host.MusicTypes
import net.seilent.funekit.screens.host.pageThumbAtSwap
import net.seilent.funekit.screens.host.pageThumbsAtTurn
import net.seilent.funekit.screens.music.HUB_ALBUMS
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.headerWord
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funekit.screens.music.hub.HubDraw
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.HubPaint
import net.seilent.funekit.screens.music.hub.hubThumbAt
import net.seilent.funekit.screens.music.hub.look
import net.seilent.funekit.screens.music.pivots
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt
import net.seilent.funekit.kit.Ink as KitInk

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MusicMotionSheetTest {
    private val sc = MusicScenes()
    private val dev = sc.a105
    private val board = "a105"
    private val s = sc.pageScale(dev)
    private val w = dev.w
    private val h = dev.h
    private val accent = sc.accent
    private val forms = MoveForms.board(TokBoard.a105)
    private val bands = groundBands(h, false)
    private val root = File(sc.render.root, FOLDER)
    private val items = homeKeys(false).map { it.word }

    init {
        KitInk.scheme = Scheme.Dark
    }

    private fun style(r: Role) = roleStyle(r, s, sc.density, KitInk.white, ppu = s.stdPpu)

    private fun measure(t: String, r: Role): Word = sc.measurer.word(t, r, style(r), sc.fonts, sc.density, null, s.board.fontHanMinPx)

    private val homeWords = items.map { measure(it, Roles.homeItem) }
    private val watermark = measure(WATERMARK, Roles.watermark)
    private val layerPaint = Paint()

    private val stubHome = object : HomePaint {
        override val quickplay = false

        override fun peekAlpha(at: Long) = 0f

        override fun baseline(item: Int) = Tok.homeFirstBaseline + item * Tok.homePitch

        override fun DrawScope.peek(alpha: Float, now: Long, rec: DrawRecord?) = Unit

        override fun DrawScope.home(look: HomeMove, now: Long, rec: DrawRecord?) = homeAt(look.items, look.sel, look.selAlpha, rec)
    }

    private val noDrawer = object : PagePaint {
        override val chrome: Chrome? = null
        override val header: Word? = null
        override val item = -1
        override val grounded = true
        override val kind = PageKind.Plain
        override val top = 0
        override val bottom = h
        override val count = 0

        override fun rowY(i: Int) = 0

        override fun DrawScope.ground(leave: Float, arrive: Float) = Unit

        override fun DrawScope.row(i: Int, y: Int, now: Long, rec: DrawRecord?, name: String) = Unit
    }

    private fun DrawScope.homeAt(ha: Float, sel: Int, selAlpha: Float, rec: DrawRecord?) {
        val sp = s.stdPpu
        val x = penPx(pen64(Tok.homeTextX, sp))
        val last = items.lastIndex
        val wb = px(max(s.board.homeWatermarkBaseline, Tok.homeFirstBaseline + last * Tok.homePitch + Tok.homeWatermarkGap), sp).toFloat()
        val wa = Roles.watermark.alpha * ha
        word(watermark, x, wb, KitInk.white, wa)
        rec?.word("home.watermark", watermark, x, wb, wa)
        val c = Offset(px(Tok.homeRingX, sp).toFloat(), px(Tok.homeRingY, sp).toFloat())
        val d = px(Tok.homeRingSize, sp)
        val stroke = px(Tok.homeRingStroke, sp).toFloat()
        val ra = Tok.alpha_mid * ha
        val slot = (d / HALF).toFloat()
        ring(c, d.toFloat(), stroke, KitInk.white, ra)
        glyph(Glyphs.play, c, slot, KitInk.white, ra)
        rec?.ring("home.ring", c, d.toFloat(), ra)
        rec?.glyphs("home.ring.glyph", listOf(Glyphs.play), c, slot, ra, d.toFloat(), stroke)
        homeWords.forEachIndexed { i, wd ->
            val a = if (i == sel) selAlpha else ha
            val ia = a * (if (i == HOME_FOCUS) Roles.homeItem.alpha else Tok.type_homeItem_alphaDim)
            val base = px(Tok.homeFirstBaseline + i * Tok.homePitch, sp).toFloat()
            word(wd, x, base, KitInk.white, ia)
            rec?.word("home.item$i", wd, x, base, ia)
        }
    }

    private val drawerStub = Drawer(s, Chrome(s, Word.none, emptyList()), DrawerState())

    private class Hub(val st: PageStack<Screen>, val mp: MovePaint, val m: HubModel, val d: HubDraw, val c: Chrome, val screen: Screen.Music)

    private fun hub(atHome: Boolean): Hub {
        val (m, d) = sc.hub(s, HUB_ALBUMS)
        sc.fill(m, d)
        val c = chromeOf(sc.measurer, sc.fonts, s, sc.density, MusicPage.Hub.headerWord ?: "", MusicPage.Hub.pivots, sc.covers).also { it.select(HUB_ALBUMS) }
        val env = MusicEnv(s, s, sc.measurer, sc.fonts, sc.density, sc.covers, bands, accent, false, Arbiter(s), { 0L }, {}, s)
        val types = MusicTypes(env, { -1 }, MusicChromes(c, c, c, c, c, c, c), RuntimeEnvironment.getApplication())
        val screen = Screen.Music(MusicEntry(0L, MusicPage.Hub))
        val sides = launcherSides(s, s, stubHome, { 0f }, noDrawer) { HubPaint(d, c, items.indexOf(MusicPage.Hub.headerWord ?: ""), bands, accent) }
        val move = PageMove()
        val mp = MovePaint(move)
        val st = PageStack<Screen>(
            forms,
            { if (it is Screen.Music) m.kind else PageKind.Plain },
            move = move,
            started = { t ->
                thumbsAtTurn(t, drawerStub, 0, 0) {}
                pageThumbsAtTurn(t) { types.thumb(m) }
            },
            swapped = { top, at ->
                thumbAtSwap(top, at, drawerStub) {}
                pageThumbAtSwap(top, at) { types.thumb(m) }
            },
        ) { t ->
            mp.ends(t, sides.home(), sides.side(t.from), sides.side(t.to), forms)
        }
        if (!atHome) st.pages.add(screen)
        return Hub(st, mp, m, d, c, screen)
    }

    private fun DrawScope.page(hb: Hub, now: Long, rec: Regions?, fade: Float) {
        val hr = rec?.let { HubRegions(it) }
        pageGround(bands, accent)
        with(hb.d) { content(HUB_ALBUMS, now, true, hr, "page") { r -> hb.m.look(HUB_ALBUMS, r, now, true) } }
        chrome(hb.c, now)
        rec?.chrome("page.chrome", hb.c, now, w)
        hb.c.clearParts()
        if (fade <= 0f) return
        hubThumbAt(hb.m, hb.d.geo, HUB_ALBUMS, 0)?.let {
            thumb(it, fade)
            rec?.thumbParts("page.thumb", it, Tok.scrollbar_alpha * fade, bands, accent)
        }
    }

    private fun DrawScope.world(hb: Hub, now: Long, rec: Regions?, fade: Float) {
        val st = hb.st
        if (st.phase != Phase.Rest && st.turn != null) {
            with(hb.mp) { drawMove(now, rec?.let { HubRegions(it) }) }
            return
        }
        if (st.top == null) homeAt(1f, -1, 0f, rec) else page(hb, now, rec, fade)
    }

    private class Act(val at: Long, val act: () -> Unit)

    private class Case(
        val name: String,
        val note: String,
        val st: PageStack<Screen>,
        val acts: List<Act>,
        val from: Long,
        val end: () -> Long,
        val shots: Map<Long, String>,
        val rules: List<Pair<String, String>>,
        val quiet: String,
        val paint: DrawScope.(Long, Regions?) -> Unit,
    )

    private fun t2Case(): Case {
        val hb = hub(true)
        return Case(
            "t2", "home music to the music hub on ALBUMS, as funeOS main.cpp t2 (home music selected at 1000, enter_hub on kAlbumPivot); $T2_FORM", hb.st,
            listOf(Act(0L) { hb.st.push(hb.screen, MoveKind.T2) }), 0L, { hb.st.move.endAt },
            mapOf(T2_SHOTS[0] to "t2-100", T2_SHOTS[1] to "t2-300", T2_SHOTS[2] to "t2-450", T2_SHOTS[3] to "t2-600"),
            listOf("home.item" to HOME_TEXT, "home.watermark" to HOME_TEXT), MOVE_QUIET,
        ) { t, rec -> world(hb, t, rec, hb.m.fade.at(t)) }
    }

    private fun jumpCase(name: String, note: String, close: Boolean, shots: Map<Long, String>): Case {
        val hb = hub(false)
        val g = JumpGrid().also { it.open(hb.m.avail(), 0, s.stdH) }
        val ink = JumpInk(
            measure("exit", Roles.jumpExit),
            (0 until Section.count).map { sc.measurer.word(Section.letter(it), Roles.jumpCell, style(Roles.jumpCell), sc.fonts, sc.density, sc.covers, s.board.fontHanMinPx) },
        )
        val cells = JumpCells(s)
        val o = Overlay(OverKind.Jump).also { it.lead = JUMP_LEAD }
        val st = hb.st
        val fade = ThumbFade().also { it.track(true, false, SWAP - JUMP_OPEN) }
        val acts = listOf(Act(0L) { st.open(o) }) + if (close) listOf(Act(CLOSE_AT) { st.close() }) else emptyList()
        val from = if (close) CLOSE_AT else 0L
        return Case(name, note, st, acts, from, { from + o.dur() }, shots, emptyList(), FADE_QUIET) { t, rec ->
            val open = st.overlay
            if (open == null) {
                world(hb, t, rec, fade.at(t))
            } else {
                val look = open.jumpLook(t)
                val v = look.alpha
                val dy = (look.dyU * s.stdPpu).roundToInt().toFloat()
                if (rec != null && v >= 1f) {
                    rec.residual = true
                    rec.residualWhy = JUMP_LOUD
                }
                if (rec == null) {
                    layer(null, look.page, layerPaint) { world(hb, t, null, fade.at(t)) }
                } else {
                    rec.fade(look.page * (1 - v)) { layer(null, look.page, layerPaint) { world(hb, t, rec, fade.at(t)) } }
                }
                val pageRegions = rec?.count ?: 0
                layer(null, v, layerPaint) { translate(0f, dy) { jumpGrid(g, ink, cells, s, g.offset, t) } }
                if (rec != null) {
                    rec.fade(v) { rec.move(0f, dy) { rec.jump("jump", g, ink, cells, s, g.offset, t, h) } }
                    if (v < 1f) {
                        rec.overlap(pageRegions)
                        rec.regions.filter { it.name == SEARCH && it.exclude == null }.forEach { it.exclude = SEARCH_FADE }
                    }
                }
            }
        }
    }

    private fun cases(): List<Case> = listOf(
        t2Case(),
        jumpCase("t14-open", "the jump grid cross fade over the music hub's ALBUMS grid, as main.cpp t14:<ms>:albums", false, mapOf(T14_EARLY to "t14-150-albums", T14_LATE to "t14-500-albums")),
        jumpCase("t14-close", "the jump grid closing 600 ms after the open over the ALBUMS grid, as main.cpp t14x:120:albums", true, mapOf(CLOSE_AT + T14X to "t14x-120-albums")),
    )

    private fun shot(c: Case, t: Long, rec: Regions?): Bitmap = sc.draw(dev) { c.paint(this, t, rec) }

    private fun play(c: Case): Pair<Int, List<Tile>> {
        val dir = File(root, "$board/${c.name}")
        dir.deleteRecursively()
        val acts = c.acts.sortedBy { it.at }
        var next = 0
        fun at(t: Long) {
            while (next < acts.size && acts[next].at <= t) acts[next++].act()
            c.st.frame(t)
        }
        acts.map { it.at }.filter { it < c.from }.distinct().sorted().forEach { at(it) }
        at(c.from)
        val last = c.end()
        val frames = generateSequence(c.from) { it + STEP }.takeWhile { it <= last }.toSet()
        dir.mkdirs()
        val names = mutableListOf<String>()
        val tiles = mutableListOf<Tile>()
        fun take(t: Long) {
            val kind = c.shots[t]
            if (kind == null && t !in frames) return
            val rec = kind?.let { sc.regions(dev, s, c.rules).also { r -> r.residualWhy = c.quiet } }
            val bmp = shot(c, t, rec)
            if (t in frames) {
                val f = "f%04d.png".format(names.size)
                File(dir, f).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
                names += f
            }
            if (kind != null) {
                tiles += sc.render.tile(FOLDER, "$board-$kind", "${dev.label} $kind", listOf(sc.render.facts(dev, Nav.None, s), "${c.name} at $t ms", c.note), bmp, emptyList(), s.stdPpu, rec)
            } else {
                bmp.recycle()
            }
        }
        take(c.from)
        val times = (frames + c.shots.keys + acts.map { it.at }).filter { it > c.from }.toSortedSet()
        for (t in times) {
            at(t)
            take(t)
        }
        if (names.isNotEmpty()) File(dir, "anim.json").writeText("{\"fps\": $FPS, \"frames\": [" + names.joinToString(", ") { "\"$it\"" } + "]}\n")
        return names.size to tiles
    }

    @Test
    fun musicMotionFramesAndShotTiles() {
        val lines = mutableListOf("# Music hub motion frames at A105", "", "Frames at $FPS fps through the kit MovePaint with the hub side from launcherSides; shot tiles carry `<tile>.regions.json` for `kit/tools/inkband.py`.", "")
        for (c in cases()) {
            val (count, tiles) = play(c)
            val shots = tiles.joinToString(", ") { "`${File(it.path).name}`" }
            lines += "- `$FOLDER/$board/${c.name}/`: $count frames; ${c.note}" + if (shots.isEmpty()) "" else "; shots $shots"
            if (tiles.isNotEmpty()) sc.render.write(Sheet(FOLDER, c.name, listOf("${c.name} at the funeOS shot times: ${c.note}."), tiles))
        }
        sc.render.index(FOLDER, lines)
    }

    @Test
    fun songSheetTiles() {
        val tiles = listOf(sc.r1, sc.a105).flatMap { d ->
            listOf(T12_EARLY to "t12-150", T12_LATE to "t12-500").map { (ms, kind) ->
                val hs = sc.hubShot(d, HUB_SONGS)
                val open = hs.knobs(T12_STEPS, KNOBS_AT) + T12_OPEN
                val t = hs.target(hs.m.pane.focus.row)
                val sheet = sc.menuShot(hs.s, MenuForm.Sheet, t.title, sheetWords(t, runBlocking { sc.fake.library.view().pinned(Kind.Song, t.id) }, true, emptyList(), goArtist = sc.goes(t)), open)
                val shot = open + ms
                val rules = if (d == sc.r1 && ms == T12_EARLY) listOf(SHEET_THUMB to THUMB_565) else emptyList()
                val rec = sc.regions(d, hs.s, rules).also { it.residualWhy = SONG_PANEL }
                sc.tile(FOLDER, d, kind, hs.s, listOf("as funeOS t12:$ms: SONGS, three knob steps from 2600 to row 3, the row's song sheet opened 400 ms after the last step ($open ms), $ms ms into its rise", SONG_PANEL), rec) {
                    overPage(sc, rec, sheet, hs.s, shot, OLD_SONG_ITEMS, SONG_PANEL) { pr -> with(hs) { page(shot, pr) } }
                }
            }
        }
        sc.render.write(Sheet(FOLDER, "t12", listOf("The song sheet rising over the real hub SONGS row 3 beside funeOS t12-150 and t12-500."), tiles))
    }

    @Test
    fun queueMotionFrames() {
        val lines = mutableListOf("# Queue motion frames at A105 (T11)", "", "Frames at $T11_FPS fps through the kit MovePaint with the now playing and queue sides from launcherSides; review only, no regions.", "")
        for ((name, pop) in listOf("t11-push" to false, "t11-pop" to true)) {
            val r = QueueRig(sc, dev)
            r.run(QueueRig.TAP_UP, listOf(QueueRig.TAP_UP to { r.push(QueueRig.TAP_UP) }))
            val start = if (pop) T11_POP else QueueRig.TAP_UP
            if (pop) r.run(T11_POP, listOf(T11_POP to { r.pop() }))
            val end = r.st.move.endAt
            val dir = File(sc.render.root, "$T11/$board/$name")
            dir.deleteRecursively()
            dir.mkdirs()
            val names = mutableListOf<String>()
            var i = 0
            while (true) {
                val at = start + i * MS_PER_S / T11_FPS
                if (at > end) break
                r.run(at)
                val bmp = sc.draw(dev) { with(r) { world(at, null) } }
                val f = "f%04d.png".format(names.size)
                File(dir, f).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
                bmp.recycle()
                names += f
                i++
            }
            File(dir, "anim.json").writeText("{\"fps\": $T11_FPS, \"frames\": [" + names.joinToString(", ") { "\"$it\"" } + "]}\n")
            lines += "- `$T11/$board/$name/`: ${names.size} frames; " + if (pop) "the queue's T4 pop into now playing at 6490 with npPop(motion.npContentDelay)" else "now playing's title tap pushing the queue with T3 at 5290"
        }
        sc.render.index(T11, lines)
    }

    companion object {
        private const val FOLDER = "musicmotion"
        private const val T11 = "musicmotion/t11"
        private const val T11_FPS = 60
        private const val MS_PER_S = 1000L
        private const val T11_POP = 6490L
        private const val T12_STEPS = 3
        private const val T12_OPEN = 400L
        private const val T12_EARLY = 150L
        private const val T12_LATE = 500L
        private const val SHEET_THUMB = "sheet.thumb"
        private const val THUMB_565 = "the R1 reference is RGB565: 150 ms into the sheet fade its panel beside the thumb steps between 16 and 24 in blue (median 24, 20, 16) where funeplayer's reads 23, 23, 23, so the blue local ground reads 7 levels low and the peak 50 against 44, while the thumb matches in place, extent and level (66, 65, 66 against 67)"
        private const val FPS = 40
        private const val STEP = 1000L / FPS
        private const val PNG_QUALITY = 100
        private const val HALF = 2
        private const val HOME_FOCUS = 0
        private const val CLOSE_AT = 600L
        private const val T14X = 120L
        private const val T14_EARLY = 150L
        private const val T14_LATE = 500L
        private val T2_SHOTS = listOf(100L, 300L, 450L, 600L)
        private const val WATERMARK = "fune"
        private const val T2_FORM = "the zoom content form every board takes at funeOS v0.4.5 (MoveForms.board(TokBoard.a105)), the grid ramping in from motion.t2FadeDelay"
        private const val HOME_TEXT = "funeplayer's own home items and watermark; funeOS has music, bluetooth, playlists, history, apps, settings"
        private const val SWAP = 1300L
        private const val JUMP_OPEN = 2600L
        private const val MOVE_QUIET = "the T2 frames show funeOS home content the scene does not draw (its own home items)"
        private const val FADE_QUIET = "below full alpha the grid cross fades over the funeOS page under it"
        private const val SEARCH = "jump.search"
        private const val SEARCH_FADE = "below full alpha the search cell sits on the bottom grid row, whose funeOS covers ink its window past the fixture art's contrast"
        private const val JUMP_LEAD = 17L
        private const val JUMP_LOUD = "the opaque jump grid covers the page, so every funeOS mark on it is a kit element"
    }
}
