package net.seilent.funeplayer.launcher.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.window.layout.FoldingFeature
import androidx.window.testing.layout.TestWindowLayoutInfo
import androidx.window.testing.layout.WindowLayoutInfoPublisherRule
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.StatusBox
import net.seilent.funekit.kit.npStatus
import net.seilent.funekit.kit.statusLine
import net.seilent.funekit.kit.art.ArtKey
import net.seilent.funekit.kit.home.HomeInk
import net.seilent.funekit.kit.home.homeInk
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funekit.screens.host.musicEntry
import net.seilent.funekit.screens.music.HUB_ALBUMS
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.cellAt
import net.seilent.funekit.screens.music.hub.hubShown
import net.seilent.funekit.screens.music.nowplaying.NpSplit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import androidx.window.testing.layout.FoldingFeature as testFold

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1080dp-h2520dp-mdpi")
class PostureLayerTest {
    private val publisher = WindowLayoutInfoPublisherRule()
    private val rule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val chain: RuleChain = RuleChain.outerRule(publisher).around(rule)

    private val none = Insets(0, 0, 0, 0)
    private val w = Window(W, H, SDK, none, none, none, none, none)
    private val np = scale(w, Nav.None, Surface.NowPlaying)
    private val page = scale(w, Nav.None, Surface.Page)
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private val bg = Ink.bg.toArgb()
    private var ask by mutableLongStateOf(0L)
    private var split: NpSplit? = null
    private lateinit var stack: PageStack<Screen>
    private var homeInk: HomeInk? = null
    private var hubChrome: Chrome? = null

    private fun launcher() {
        val home = scale(w, Nav.None, Surface.Home)
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.fillMaxSize().background(Ink.bg)) {
                    Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                        val s = rememberNpSplit(LocalActivity.current as ComponentActivity, w, Nav.None, np, page.left)
                        SideEffect { split = s }
                        LauncherPages(
                            null, { null }, home, page, 0, false, {},
                            music = suspend { music },
                            npScale = np,
                            npSplit = s,
                            npAsk = ask,
                            onInks = { i, c ->
                                homeInk = i
                                hubChrome = c
                            },
                        ) { stack = it }
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun settle() {
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(FRAME)
    }

    private fun play() = runBlocking {
        val id = fake.library.view().page(Listing.Songs, 0, 1).rows.first().id
        fake.player.play(listOf(id), 0, 0)
    }

    private fun fold(half: Boolean) {
        val features = if (half) listOf(testFold(rule.activity, state = FoldingFeature.State.HALF_OPENED, orientation = FoldingFeature.Orientation.HORIZONTAL)) else emptyList()
        rule.runOnUiThread { publisher.overrideWindowLayoutInfo(TestWindowLayoutInfo(features)) }
        settle()
        settle()
    }

    private fun draw(): Bitmap {
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        return b
    }

    private fun shot(s: Scale = np, box: StatusBox = npStatus(s), dx: Int = 0): Bitmap {
        val model = ViewModelProvider(rule.activity)[LauncherModels::class.java].music.np
        rule.runOnUiThread {
            model.resetFocus(SystemClock.uptimeMillis())
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeByFrame()
        val b = draw()
        val line = statusLine(s, box)
        val left = dx + px(box.left, s.stdPpu)
        Canvas(b).drawRect(left.toFloat(), line.top.toFloat(), b.width.toFloat(), (line.top + line.size).toFloat(), Paint().apply { color = bg })
        return b
    }

    private fun write(b: Bitmap, name: String) {
        val f = File(BUILT, "$name.png")
        f.parentFile!!.mkdirs()
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    }

    private fun hubOnTop(): HubModel {
        val e = (stack.top as Screen.Music).entry
        return ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[e] as HubModel
    }

    private fun coversIn(m: HubModel): Boolean {
        val geo = HubGeo(page)
        val map = m.panes[HUB_ALBUMS].map ?: return false
        val rows = hubShown(m, geo, HUB_ALBUMS) ?: return false
        for (r in rows) {
            for (k in 0 until map.cells(r)) {
                val ref = (m.cellAt(r, k) ?: return false).ref ?: continue
                if (ArtKey.Cover(ref, geo.grid.tile) !in m.art) return false
            }
        }
        return true
    }

    private fun waitForCovers() {
        val m = rule.runOnUiThread { hubOnTop() }
        rule.waitUntil(COVER_WAIT_MS) {
            rule.runOnUiThread { Snapshot.sendApplyNotifications() }
            rule.mainClock.advanceTimeByFrame()
            rule.runOnUiThread { coversIn(m) }
        }
        settle()
    }

    private fun waitForArt(side: Int) {
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].music.np
        rule.waitUntil(ART_WAIT_MS) {
            rule.runOnUiThread { Snapshot.sendApplyNotifications() }
            rule.mainClock.advanceTimeByFrame()
            rule.runOnUiThread { m.art?.width == side }
        }
        settle()
    }

    private fun npOnTop(): Boolean = stack.phase == Phase.Rest && (stack.top as? Screen.Music)?.page == MusicPage.NowPlaying

    private fun openNowPlaying() {
        play()
        launcher()
        settle()
        rule.runOnUiThread { ask = STAMP }
        settle()
        settle()
        assertTrue(npOnTop())
    }

    @Test
    fun aHalfOpenedFoldDrawsNowPlayingSplitAndFlatDrawsTheFlatPage() {
        openNowPlaying()
        assertNull(split)
        val g = NpLayout(np)
        val px = g.artX + 2
        val py = g.artY + g.artSide - 2
        waitForArt(g.artSide)
        val flat = shot()
        write(flat, "flat")
        assertNotEquals(bg, flat.getPixel(px, py))

        fold(true)
        val s = split
        assertNotNull(s)
        s!!
        assertTrue(npOnTop())
        waitForArt(s.upper.g.artSide)
        val half = shot(s.upper.g.s, dx = s.upper.x)
        write(half, "half")
        val u = s.upper
        assertNotEquals(bg, half.getPixel(u.x + u.g.artX + u.g.artSide / 2, u.y + u.g.artY + u.g.artSide / 2))
        val l = s.lower
        val ringTop = l.y - l.dy + l.g.ringCy - l.g.ringD / 2 + l.g.ringStroke / 2
        assertNotEquals(bg, half.getPixel(l.x + l.g.ringCx(1), ringTop))
        assertTrue(ringTop >= l.y)
        for (x in 0 until half.width) assertEquals("fold row x $x", bg, half.getPixel(x, l.y))
        val inUpperArt = px >= u.x + u.g.artX && px < u.x + u.g.artX + u.g.artSide && py >= u.g.artY && py < u.g.artY + u.g.artSide
        assertFalse(inUpperArt)
        assertEquals(bg, half.getPixel(px, py))

        fold(false)
        assertNull(split)
        assertTrue(npOnTop())
        waitForArt(g.artSide)
        assertNotEquals(bg, shot().getPixel(px, py))
    }

    @Test
    fun aHubOnTopDrawsTheSamePixelsFlatAndHalfOpened() {
        launcher()
        settle()
        rule.runOnUiThread {
            val models = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages
            stack.push(Screen.Music(musicEntry(stack.entry(), MusicPage.Hub, MoveKind.T2, (stack.top as? Screen.Music)?.music, models)), MoveKind.T2)
        }
        repeat(QUIET) { settle() }
        waitForCovers()
        val stackBefore = stack
        val inkBefore = homeInk
        val chromeBefore = hubChrome
        assertNotNull(inkBefore)
        assertNotNull(chromeBefore)
        val flat = draw()
        fold(true)
        assertNotNull(split)
        assertSame(stackBefore, stack)
        assertSame(inkBefore, homeInk)
        assertSame(chromeBefore, hubChrome)
        waitForCovers()
        assertTrue(flat.sameAs(draw()))
    }

    private companion object {
        const val W = 1080
        const val H = 2520
        const val SDK = 35
        const val FRAME = 16L
        const val SETTLE = 1000L
        const val STAMP = 5000L
        const val QUIET = 5
        const val COVER_WAIT_MS = 10_000L
        const val ART_WAIT_MS = 10_000L
        const val PNG_QUALITY = 100
        const val BUILT = "build/sheets/posture/built"
    }
}
