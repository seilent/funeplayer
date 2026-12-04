package net.seilent.funeplayer.music.sheet

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.gen.TokBoard
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Scheme
import net.seilent.funekit.kit.Word
import net.seilent.funekit.kit.art.decodeArt
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.home.HomeMenu
import net.seilent.funekit.kit.home.homeInk
import net.seilent.funekit.kit.motion.MoveForms
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.PageMove
import net.seilent.funekit.kit.quickplay.QpLayout
import net.seilent.funekit.kit.quickplay.QuickplayState
import net.seilent.funekit.kit.quickplay.qpBoxes
import net.seilent.funekit.kit.quickplay.qpInk
import net.seilent.funekit.kit.quickplay.qpTiles
import net.seilent.funekit.kit.stack.DrawRecord
import net.seilent.funekit.kit.stack.MovePaint
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PagePaint
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.kit.stack.Turn
import net.seilent.funekit.kit.touch.ListTouch
import net.seilent.funekit.scale
import net.seilent.funekit.screens.music.sheet.HubRegions
import net.seilent.funekit.screens.music.sheet.MusicScenes
import net.seilent.funekit.sheet.Dev
import net.seilent.funekit.sheet.Regions
import net.seilent.funekit.sheet.Sheet
import net.seilent.funekit.sheet.Tile
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.screens.host.ApiQuickplay
import net.seilent.funekit.screens.host.LauncherHomePaint
import net.seilent.funeplayer.launcher.ui.Screen
import net.seilent.funeplayer.launcher.ui.homeKeys
import net.seilent.funeplayer.launcher.ui.homeSub
import net.seilent.funeplayer.launcher.ui.launcherSides
import net.seilent.funeplayer.launcher.ui.popKindOf
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.HUB_ALBUMS
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.PageModels
import net.seilent.funekit.screens.music.headerWord
import net.seilent.funekit.screens.music.hub.HUB_ARTISTS
import net.seilent.funekit.screens.music.hub.HubPaint
import net.seilent.funekit.screens.music.pivots
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.coroutines.EmptyCoroutineContext
import net.seilent.funekit.kit.touch.Kind as TouchKind

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class HubNavMotionSheetTest {
    private val sc = MusicScenes()
    private val accent = sc.accent
    private val items = homeKeys(false).map { it.word }
    private val peekData = runBlocking { ApiQuickplay(sc.fake.library, sc.fake.player, sc.fake.quickplay).load(Tok.quickplay_tiles.toInt()) }.copy(pins = emptyList(), history = emptyList())
    private val popKind: (Turn<Screen>) -> MoveKind = { popKindOf(it, false, homeKeys(false), PageModels()) }

    init {
        Ink.scheme = Scheme.Dark
    }

    private inner class Board(val dev: Dev, tok: TokBoard.Board, val nav: Nav) {
        val name = sc.boards.getValue(dev)
        val s = sc.pageScale(dev, nav)
        val hs = scale(dev.window(nav), nav, Surface.Home)
        val forms = MoveForms.board(tok)
        val bands = groundBands(dev.h, false)

        private val keys = homeKeys(false)
        private val qink = qpInk(sc.measurer, sc.fonts, hs, sc.density)
        private val qp = QuickplayState().also { it.data = peekData }
        private val layout = QpLayout(hs, qpTiles(peekData), qink.hint.size)

        init {
            runBlocking {
                val v = sc.fake.library.view()
                for (i in 0 until layout.count) {
                    val side = layout.rect(i, 0L).w
                    val ref = layout.tiles[i].item.art as? ArtRef ?: continue
                    val b = v.art(ref, side)?.let { decodeArt(it, side) }
                    qp.putArt(ref, side, b?.asImageBitmap())
                }
            }
        }

        val home = LauncherHomePaint(
            HomeGeo(hs, keys.size),
            homeInk(sc.measurer, sc.fonts, hs, sc.density, keys, homeSub("")),
            HomeMenu(keys.size),
            false,
            layout,
            qink,
            qp,
            qpBoxes(sc.measurer, sc.fonts, layout, sc.density, sc.covers),
            ListTouch(TouchKind.Quickplay, LazyListState(), hs, CoroutineScope(EmptyCoroutineContext)),
        )

        val noDrawer = object : PagePaint {
            override val chrome: Chrome? = null
            override val header: Word? = null
            override val item = -1
            override val grounded = true
            override val kind = PageKind.Plain
            override val top = 0
            override val bottom = dev.h
            override val count = 0

            override fun rowY(i: Int) = 0

            override fun DrawScope.ground(leave: Float, arrive: Float) = Unit

            override fun DrawScope.row(i: Int, y: Int, now: Long, rec: DrawRecord?, name: String) = Unit
        }
    }

    private class Hub(val st: PageStack<Screen>, val mp: MovePaint, val c: Chrome, val screen: Screen.Music)

    private fun hub(b: Board, pivot: Int, atHome: Boolean): Hub {
        val (m, d) = sc.hub(b.s, pivot)
        sc.fill(m, d)
        val c = chromeOf(sc.measurer, sc.fonts, b.s, sc.density, MusicPage.Hub.headerWord ?: "", MusicPage.Hub.pivots, sc.covers).also { it.select(pivot) }
        val screen = Screen.Music(MusicEntry(0L, MusicPage.Hub))
        val sides = launcherSides(b.hs, b.s, b.home, { 0f }, b.noDrawer) { HubPaint(d, c, items.indexOf(MusicPage.Hub.headerWord ?: ""), b.bands, accent) }
        val move = PageMove()
        val mp = MovePaint(move)
        val st = PageStack<Screen>(b.forms, { if (it is Screen.Music) m.kind else PageKind.Plain }, move = move) { t ->
            mp.ends(t, sides.home(), sides.side(t.from), sides.side(t.to), b.forms)
        }
        if (!atHome) st.pages.add(screen)
        return Hub(st, mp, c, screen)
    }

    private fun DrawScope.moving(hb: Hub, now: Long, rec: Regions?) {
        val st = hb.st
        require(st.phase != Phase.Rest && st.turn != null) { "the shot at $now falls outside the move" }
        with(hb.mp) { drawMove(now, rec?.let { HubRegions(it) }) }
    }

    private class Act(val at: Long, val act: () -> Unit)

    private fun run(b: Board, hb: Hub, acts: List<Act>, shots: Map<Long, String>, rules: (Long) -> List<Pair<String, String>>, quiet: String, note: (Long) -> String): List<Tile> {
        val queue = acts.sortedBy { it.at }
        val first = queue.first().at
        val last = shots.keys.max()
        val ticks = generateSequence(0L) { it + STEP }.takeWhile { it <= last }.filter { it >= first }
        val times = (ticks + queue.map { it.at } + shots.keys).toSortedSet()
        var next = 0
        val tiles = mutableListOf<Tile>()
        for (t in times) {
            while (next < queue.size && queue[next].at <= t) queue[next++].act()
            hb.st.frame(t)
            val kind = shots[t] ?: continue
            val rec = sc.regions(b.dev, b.s, rules(t)).also { it.residualWhy = quiet }
            val bmp = sc.draw(b.dev) { moving(hb, t, rec) }
            tiles += sc.render.tile(FOLDER, "${b.name}-$kind", "${b.dev.label} $kind", listOf(sc.render.facts(b.dev, b.nav, b.s), note(t)), bmp, emptyList(), b.s.stdPpu, rec)
        }
        return tiles
    }

    @Test
    fun navBarT2Shots() {
        for (b in listOf(Board(sc.a105, TokBoard.a105, Nav.Buttons), Board(sc.r1, TokBoard.r1, Nav.Buttons))) {
            val hb = hub(b, HUB_ALBUMS, true)
            val shots = (0L..T2_LAST step T2_EVERY).associate { T2_AT + it to "navbar-t2-$it" }
            val tiles = run(b, hb, listOf(Act(T2_AT) { hb.st.push(hb.screen, MoveKind.T2) }), shots, { t -> HOME_RULES + if (b.name == R1) r1Rules(t - T2_AT) else emptyList() }, T2_QUIET) { t ->
                "as funeOS t2:${t - T2_AT}:navon: NAV BAR ON on a Buttons window whose bar is navH tall, home music selected at 1000 (main.cpp t2), the hub on ALBUMS; shot at $t, the move canvas alone as the launcher draws it"
            }
            sc.render.write(Sheet(FOLDER, "navbar-t2-${b.name}", listOf("The T2 from home music to the hub on ALBUMS with NAV BAR ON at ${b.dev.label}, beside funeOS navbar-t2-0 to navbar-t2-880."), tiles))
        }
    }

    @Test
    fun headerTapT4hShot() {
        for (b in listOf(Board(sc.a105, TokBoard.a105, Nav.None), Board(sc.r1, TokBoard.r1, Nav.None))) {
            val hb = hub(b, HUB_ARTISTS, false)
            val acts = listOf(
                Act(DOWN_AT) { hb.c.press(Chrome.HEADER) },
                Act(UP_AT) {
                    hb.c.lift()
                    hb.st.back(popKind)
                    hb.c.settle()
                    hb.c.tick(UP_AT, hb.st.moving)
                },
            )
            val tiles = run(b, hb, acts, mapOf(UP_SHOT to "press-0-header-up"), { HOME_RULES }, ARTISTS_QUIET) { t ->
                "as funeOS press:0:header:up: the hub on ARTISTS, a down on the header word at 3000, the up at 3150 runs the page back (T4h) with the header kept lit while the stack moves, as the launcher passes leavesLit and funeOS leave_lit; shot at $t, ${t - UP_AT} ms into the T4h"
            }
            sc.render.write(Sheet(FOLDER, "press-header-up-${b.name}", listOf("The header tap on the hub 20 ms into its T4h at ${b.dev.label}, beside funeOS press-0-header-up."), tiles))
        }
    }

    companion object {
        private const val FOLDER = "musicmotion"
        private const val STEP = 16L
        private const val T2_AT = 1000L
        private const val T2_EVERY = 40L
        private const val T2_LAST = 880L
        private const val DOWN_AT = 3000L
        private const val UP_AT = 3150L
        private const val UP_SHOT = 3170L
        private const val HOME_TEXT = "funeplayer's home items and watermark, funeOS has music, bluetooth, playlists, history, apps, settings"
        private const val T2_QUIET = "the arriving ALBUMS grid tiles draw this fixture's covers, gated on their edges only, and funeOS draws its nav glyph row in the nav band"
        private const val ARTISTS_QUIET = "the leaving ARTISTS rows carry the funeOS fixture's album covers in their thumb strips, which the regions skip"
        private const val R1 = "r1"
        private const val FIRST_FADE = 640L
        private const val COVER_AT = 680L
        private val STEP_AT = listOf(680L, 720L)
        private const val THUMB = "arrive.thumb"
        private const val THUMB_STEP = "arrive.thumb.y295"
        private const val THUMB_565 = "the R1 reference is RGB565: 6 ms into the grid fade the thumb is one green step (20 to 24) over its ground, which the measured ground masks row by row unlike this gradient ground, so the parts read other boxes"
        private const val GROUND_565 = "the R1 reference is RGB565: its accent ground steps from 41 to 33 at y 316 inside this part, where funeplayer's ground is a gradient, so the part's local ground and peak read apart while the thumb matches in place, extent and peak above the step"
        private const val COVER = "arrive.row0.cell1"
        private const val COVER_FADE = "below full alpha the funeOS fixture cover's dark top rows (a vertical ramp, 89 to 162 levels at 880 ms on R1) fall under the half contrast of this fixture's flat art, so its top edge cannot be measured"

        private fun r1Rules(ms: Long): List<Pair<String, String>> = listOfNotNull(
            if (ms == FIRST_FADE) THUMB to THUMB_565 else null,
            if (ms in STEP_AT) THUMB_STEP to GROUND_565 else null,
            if (ms == COVER_AT) COVER to COVER_FADE else null,
        )
        private val HOME_RULES = listOf("home.item" to HOME_TEXT, "home.watermark" to HOME_TEXT)
    }
}
