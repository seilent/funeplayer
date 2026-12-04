package net.seilent.funeplayer.music.sheet

import android.graphics.Bitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Nav
import net.seilent.funekit.Roles
import net.seilent.funekit.Surface
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.gen.TokBoard
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Scheme
import net.seilent.funekit.kit.Word
import net.seilent.funekit.kit.chrome
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.motion.MoveForms
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.NpForm
import net.seilent.funekit.kit.motion.PageMove
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.pageGround
import net.seilent.funekit.kit.pen64
import net.seilent.funekit.kit.penPx
import net.seilent.funekit.kit.roleStyle
import net.seilent.funekit.kit.stack.DrawRecord
import net.seilent.funekit.kit.stack.HomeMove
import net.seilent.funekit.kit.stack.HomePaint
import net.seilent.funekit.kit.stack.MovePaint
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PagePaint
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.kit.word
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.Anchor
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.screens.music.sheet.MusicScenes
import net.seilent.funeplayer.launcher.ui.Screen
import net.seilent.funeplayer.launcher.ui.homeKeys
import net.seilent.funeplayer.launcher.ui.launcherSides
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.HUB_ALBUMS
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.headerWord
import net.seilent.funekit.screens.music.hub.HubPaint
import net.seilent.funekit.screens.music.hub.look
import net.seilent.funekit.screens.music.nowplaying.NowPlayingModel
import net.seilent.funekit.screens.music.nowplaying.NpInks
import net.seilent.funekit.screens.music.nowplaying.NpMeasure
import net.seilent.funekit.screens.music.nowplaying.NpPaint
import net.seilent.funekit.screens.music.nowplaying.NpShown
import net.seilent.funekit.screens.music.nowplaying.npFlat
import net.seilent.funekit.screens.music.nowplaying.npFrame
import net.seilent.funekit.screens.music.nowplaying.npPage
import net.seilent.funekit.screens.music.pivots
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class NowPlayingMotionSheetTest {
    private val sc = MusicScenes()
    private val dev = sc.a105
    private val s = sc.pageScale(dev)
    private val npS = scale(dev.window(Nav.None), Nav.None, Surface.NowPlaying)
    private val g = NpLayout(npS)
    private val forms = MoveForms.board(TokBoard.a105)
    private val bands = groundBands(dev.h, false)
    private val root = File(sc.render.root, FOLDER)
    private val items = homeKeys(false).map { it.word }
    private val homeWords = items.map { sc.measurer.word(it, Roles.homeItem, roleStyle(Roles.homeItem, s, sc.density, Ink.white, ppu = s.stdPpu), sc.fonts, sc.density, null, s.board.fontHanMinPx) }

    init {
        Ink.scheme = Scheme.Dark
    }

    private val home = object : HomePaint {
        override val quickplay = false

        override fun peekAlpha(at: Long) = 0f

        override fun baseline(item: Int) = Tok.homeFirstBaseline + item * Tok.homePitch

        override fun DrawScope.peek(alpha: Float, now: Long, rec: DrawRecord?) = Unit

        override fun DrawScope.home(look: HomeMove, now: Long, rec: DrawRecord?) {
            val x = penPx(pen64(Tok.homeTextX, s.stdPpu))
            homeWords.forEachIndexed { i, w -> word(w, x, px(baseline(i), s.stdPpu).toFloat(), Ink.white, Roles.homeItem.alpha * look.items) }
        }
    }

    private val noDrawer = object : PagePaint {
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

    private class Rig(val st: PageStack<Screen>, val mp: MovePaint, val m: NowPlayingModel, val np: Screen.Music, val hub: Screen.Music, val paint: DrawScope.(Long) -> Unit)

    private fun model(album: Int): Pair<NowPlayingModel, NpShown> = runBlocking {
        val v = sc.fake.library.view()
        val a = v.page(Listing.Albums, album, 1).rows.first()
        val rows = v.page(Listing.AlbumTracks(a.id), 0, 1 + g.nextTracks).rows
        val m = NowPlayingModel()
        m.feed(PlayerState(queueSize = rows.size, index = 0, track = rows.first().id, playing = true, anchor = Anchor(0, RATE, 0, true, rows.first().durationMs ?: 0L)))
        m.sync(NpShown.of(rows), 0)
        m.resetFocus(0)
        m to NpShown.of(rows.drop(1))
    }

    private fun rig(pages: List<MusicPage>, m: NowPlayingModel): Rig {
        val (hm, d) = sc.hub(s, HUB_ALBUMS)
        sc.fill(hm, d)
        val c = chromeOf(sc.measurer, sc.fonts, s, sc.density, MusicPage.Hub.headerWord ?: "", MusicPage.Hub.pivots, sc.covers).also { it.select(HUB_ALBUMS) }
        val inks = NpInks(NpMeasure(g, sc.measurer, sc.fonts, sc.density, sc.covers), m)
        val npPaint = NpPaint(g, m, listOf(npFlat(g) to inks), { null }, sc.accent)
        val hubPaint = HubPaint(d, c, items.indexOf(MusicPage.Hub.headerWord ?: ""), bands, sc.accent)
        val sides = launcherSides(s, s, home, { 0f }, noDrawer, npS) { sm -> if (sm.page == MusicPage.NowPlaying) npPaint else hubPaint }
        val move = PageMove()
        val mp = MovePaint(move)
        val hub = Screen.Music(MusicEntry(0L, MusicPage.Hub))
        val np = Screen.Music(MusicEntry(1L, MusicPage.NowPlaying))
        val st = PageStack<Screen>(forms, { if (it is Screen.Music && it.page == MusicPage.Hub) hm.kind else PageKind.Plain }, move = move) { t ->
            mp.ends(t, sides.home(), sides.side(t.from), sides.side(t.to), forms)
        }
        for (p in pages) st.pages.add(if (p == MusicPage.Hub) hub else np)
        val paint: DrawScope.(Long) -> Unit = { t ->
            m.stepTo(t)
            val top = st.top
            when {
                st.phase != Phase.Rest && st.turn != null -> with(mp) { drawMove(t, null) }
                top == np -> npPage(g, npFrame(m, g, t, false), inks.ink(t), inks.time(t, 0L), null, null, sc.accent, false, false, null)
                top == hub -> {
                    pageGround(bands, sc.accent)
                    with(d) { content(HUB_ALBUMS, t, true, null, "page") { r -> hm.look(HUB_ALBUMS, r, t, true) } }
                    chrome(c, t)
                }
                else -> with(home) { home(HomeMove(1f, -1, 0f, 1f, 0f), t, null) }
            }
        }
        return Rig(st, mp, m, np, hub, paint)
    }

    private fun play(name: String, r: Rig, acts: Map<Long, () -> Unit>, end: Long): Int {
        val dir = File(root, "a105/$name")
        dir.deleteRecursively()
        dir.mkdirs()
        val names = mutableListOf<String>()
        var t = 0L
        while (t <= end) {
            acts[t]?.invoke()
            r.st.frame(t)
            val bmp: Bitmap = sc.draw(dev) { r.paint(this, t) }
            val f = "f%04d.png".format(names.size)
            File(dir, f).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
            bmp.recycle()
            names += f
            t += STEP
        }
        File(dir, "anim.json").writeText("{\"fps\": $FPS, \"frames\": [" + names.joinToString(", ") { "\"$it\"" } + "]}\n")
        return names.size
    }

    @Test
    fun nowPlayingMotionFrames() {
        val lines = mutableListOf("# Now playing motion frames at A105", "", "Frames at $FPS fps through the kit MovePaint with the now playing side from launcherSides.", "")
        run {
            val (m, _) = model(1)
            val r = rig(listOf(MusicPage.Hub), m)
            val n = play("t7-page", r, mapOf(0L to { r.mp.npForm = NpForm.Page; r.st.push(r.np, MoveKind.T7) }), END)
            lines += "- `$FOLDER/a105/t7-page/`: $n frames; the music hub to now playing, T7 Page form (funeOS open_now_playing from a page)"
        }
        run {
            val (m, _) = model(1)
            val r = rig(emptyList(), m)
            val n = play("t7-ring", r, mapOf(0L to { r.mp.npForm = NpForm.Ring; r.st.push(r.np, MoveKind.T7) }), END)
            lines += "- `$FOLDER/a105/t7-ring/`: $n frames; home to now playing, T7 Ring form (the home ring tap), home leaving whole as funeOS v0.4.5 draws it"
        }
        run {
            val (m, _) = model(1)
            val r = rig(listOf(MusicPage.Hub, MusicPage.NowPlaying), m)
            val n = play("t8", r, mapOf(0L to { r.mp.npForm = NpForm.Page; r.st.pop(MoveKind.T8) }), END)
            lines += "- `$FOLDER/a105/t8/`: $n frames; now playing back to the music hub, T8 Page form"
        }
        run {
            val (m, next) = model(1)
            val r = rig(listOf(MusicPage.Hub, MusicPage.NowPlaying), m)
            val n = play("t9", r, mapOf(0L to { m.changed(next, 0) }), END)
            lines += "- `$FOLDER/a105/t9/`: $n frames; the next track of the album swaps in at once, as funeOS v0.4.4 track_changed draws it with no T9"
        }
        sc.render.index(FOLDER, lines)
    }

    private companion object {
        const val FOLDER = "npmotion"
        const val FPS = 40
        const val STEP = 1000L / FPS
        const val PNG_QUALITY = 100
        const val END = 1200L
        const val RATE = 48000
    }
}
