package net.seilent.funeplayer.launcher.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.ViewModelProvider
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.api.Kind
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.Toast
import net.seilent.funekit.kit.menuInk
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.SEARCH_ALBUMS
import net.seilent.funekit.screens.music.hub.SEARCH_SONGS
import net.seilent.funekit.screens.music.overlay.DELETE
import net.seilent.funekit.screens.music.overlay.DELETE_ALBUM
import net.seilent.funekit.screens.music.overlay.DELETE_SONG
import net.seilent.funekit.screens.music.overlay.KEEP_ALBUM
import net.seilent.funekit.screens.music.overlay.KEEP_SONG
import net.seilent.funekit.screens.music.overlay.SheetKind
import net.seilent.funekit.screens.music.overlay.SheetTarget
import net.seilent.funeplayer.client.Deletes
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.DelAnswer
import net.seilent.funeplayer.wire.DeleteOffer
import net.seilent.funeplayer.wire.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class LauncherDeleteTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private class Asked : Deletes {
        var offer: DeleteOffer? = null
        var answer = Reply.Deleted(DelAnswer.Done, 0)
        var guarded: Set<Pair<Kind, Long>> = emptySet()
        val asks = mutableListOf<Triple<Kind, Long, Long>>()
        val deletes = mutableListOf<Call.Delete>()

        override suspend fun offer(album: Long, generation: Long): DeleteOffer? = offer

        override suspend fun deleting(kind: Kind, id: Long, generation: Long): Boolean {
            asks += Triple(kind, id, generation)
            return (kind to id) in guarded
        }

        override suspend fun delete(kind: Kind, id: Long, generation: Long, songs: Int): Reply.Deleted {
            deletes += Call.Delete(kind, id, generation, songs)
            return answer
        }
    }

    private val none = Insets(0, 0, 0, 0)
    private val window = Window(W, H, SDK, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private val geo = HubGeo(page)
    private val holdMs = Tok.input_keyHoldMs.toLong()
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private val asked = Asked()
    private lateinit var stack: PageStack<Screen>
    private lateinit var menu: Menu
    private lateinit var toast: Toast

    private fun apply() = rule.runOnUiThread { Snapshot.sendApplyNotifications() }

    private fun sync() {
        if (rule.mainClock.currentTime < SystemClock.uptimeMillis()) rule.mainClock.advanceTimeBy(SystemClock.uptimeMillis() - rule.mainClock.currentTime)
        val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
        if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
    }

    private fun settle() {
        apply()
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        apply()
        rule.mainClock.advanceTimeByFrame()
        sync()
    }

    private fun frame() {
        apply()
        rule.mainClock.advanceTimeByFrame()
        sync()
    }

    private fun rest() {
        var frames = 0
        while (stack.phase != Phase.Rest || stack.moving) {
            frame()
            assertTrue("the stack comes to rest", ++frames < MAX_FRAMES)
        }
        settle()
    }

    private fun search(deletes: Deletes?, pivot: Int): HubModel {
        val apps = Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        val d: (suspend () -> Deletes)? = deletes?.let { x -> suspend { x } }
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, music = suspend { music }, deletes = d, onMenu = { menu = it }, onToast = { toast = it }) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        settle()
        val hub = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { stack.push(hub, MoveKind.T2) }
        rest()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Search(QUERY)))
        rule.runOnUiThread { stack.push(sc, MoveKind.T3) }
        rest()
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[sc.entry] as HubModel
        rule.runOnUiThread { m.select(pivot) }
        settle()
        settle()
        return m
    }

    private fun cell(m: HubModel, kind: SheetKind): Triple<Int, Int, SheetTarget> {
        val map = requireNotNull(m.pane.map)
        for (r in 0 until map.count) for (c in 0 until map.cells(r)) m.target(m.pivot, r, c)?.takeIf { it.kind == kind }?.let { return Triple(r, c, it) }
        throw AssertionError("premise: the pane holds a $kind cell")
    }

    private fun rowY(m: HubModel, r: Int): Float {
        val t = m.pane.track
        return geo.top + t.topOf(r) - t.q + (t.topOf(r + 1) - t.topOf(r)) / 2f
    }

    private fun press(x: Float, y: Float, opens: Boolean = true) {
        sync()
        rule.onRoot().performTouchInput { down(Offset(x, y)) }
        apply()
        rule.mainClock.advanceTimeBy(holdMs + FRAME, ignoreFrameDuration = true)
        apply()
        rule.onRoot().performTouchInput { up() }
        settle()
        if (opens) assertTrue("premise: the sheet is open", stack.overlay?.kind == OverKind.Sheet)
    }

    private fun songSheet(m: HubModel, opens: Boolean = true): SheetTarget {
        val (r, _, t) = cell(m, SheetKind.Song)
        press(X, rowY(m, r), opens)
        return t
    }

    private fun albumSheet(m: HubModel, opens: Boolean = true): SheetTarget {
        val (r, c, t) = cell(m, SheetKind.Album)
        val g = geo.grid
        press((g.x(c) + g.tile / 2).toFloat(), geo.top + m.pane.track.topOf(r) - m.pane.track.q + g.tile / 2f, opens)
        return t
    }

    private fun tap(x: Float, y: Float) {
        sync()
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
        apply()
    }

    private fun sheetItem(word: String): Float {
        val i = menu.items.indexOf(word)
        assertTrue("premise: the sheet offers $word, ${menu.items}", i >= 0)
        sync()
        rule.runOnUiThread { menu.scrollTo(i, SystemClock.uptimeMillis()) }
        settle()
        val fonts = createFontFamilyResolver(rule.activity)
        val ink = rule.runOnUiThread { menuInk(TextMeasurer(fonts, Density(1f), LayoutDirection.Ltr), fonts, menu, page, Density(1f), true, null) }
        val slot = requireNotNull(rule.runOnUiThread { menu.plan(ink).rows.firstOrNull { it.i == i } }) { "premise: the sheet shows $word after its scroll, ${menu.items}" }
        return slot.top + slot.h / 2f
    }

    private fun dialogItem(word: String): Float {
        val i = menu.items.indexOf(word)
        assertTrue("premise: the confirm offers $word, ${menu.items}", i >= 0)
        return px(Tok.contentTop, page.ppu) + (i + HALF) * px(Tok.settingsPitch, page.ppu)
    }

    private fun confirm() {
        tap(X, sheetItem(DELETE))
        settle()
        assertEquals("premise: the delete confirm is up", OverKind.Dlg, stack.overlay?.kind)
    }

    @Test
    fun aSongSheetEndsWithDelete() {
        val m = search(asked, SEARCH_SONGS)
        songSheet(m)
        assertEquals(DELETE, menu.items.last())
    }

    @Test
    fun oneYesSendsOneDelete() {
        val m = search(asked, SEARCH_SONGS)
        val t = songSheet(m)
        confirm()
        assertEquals(listOf(t.title, DELETE_SONG, KEEP_SONG), menu.items)
        tap(X, dialogItem(DELETE_SONG))
        settle()
        assertEquals(listOf(Call.Delete(Kind.Song, requireNotNull(t.track), t.generation, 1)), asked.deletes)
    }

    @Test
    fun theAlbumConfirmCountsTheOffersSongs() {
        asked.offer = DeleteOffer(4, null)
        val m = search(asked, SEARCH_ALBUMS)
        val t = albumSheet(m)
        assertEquals(DELETE, menu.items.last())
        confirm()
        assertEquals(listOf(t.title, "4 songs", DELETE_ALBUM, KEEP_ALBUM), menu.items)
        tap(X, dialogItem(DELETE_ALBUM))
        settle()
        assertEquals(listOf(Call.Delete(Kind.Album, t.id, t.generation, 4)), asked.deletes)
    }

    @Test
    fun noWriteAccessToastsWithItsHint() {
        asked.answer = Reply.Deleted(DelAnswer.NoWrite, 1)
        val m = search(asked, SEARCH_SONGS)
        songSheet(m)
        confirm()
        tap(X, dialogItem(DELETE_SONG))
        settle()
        assertEquals(NO_WRITE to NO_WRITE_HINT, toast.artist to toast.title)
        assertTrue("the toast shows", toast.visible(SystemClock.uptimeMillis()))
    }

    @Test
    fun anAlbumWithNoOfferShowsNoDelete() {
        val m = search(asked, SEARCH_ALBUMS)
        albumSheet(m)
        assertFalse("${menu.items}", DELETE in menu.items)
    }

    @Test
    fun aSongBeingDeletedOpensNoSheet() {
        val m = search(asked, SEARCH_SONGS)
        val track = requireNotNull(cell(m, SheetKind.Song).third.track)
        asked.guarded = setOf(Kind.Song to track)
        val top = stack.top
        val t = songSheet(m, opens = false)
        assertNull("${stack.overlay}", stack.overlay)
        assertEquals(top, stack.top)
        assertFalse("no toast shows", toast.visible(SystemClock.uptimeMillis()))
        assertEquals(listOf(Triple(Kind.Song, track, t.generation)), asked.asks)
    }

    @Test
    fun anAlbumWithASongBeingDeletedOpensNoSheet() {
        asked.offer = DeleteOffer(4, null)
        val m = search(asked, SEARCH_ALBUMS)
        val album = cell(m, SheetKind.Album).third.id
        asked.guarded = setOf(Kind.Album to album)
        val top = stack.top
        val t = albumSheet(m, opens = false)
        assertNull("${stack.overlay}", stack.overlay)
        assertEquals(top, stack.top)
        assertFalse("no toast shows", toast.visible(SystemClock.uptimeMillis()))
        assertEquals(listOf(Triple(Kind.Album, album, t.generation)), asked.asks)
    }

    @Test
    fun noDeletesShowsNoDelete() {
        val m = search(null, SEARCH_SONGS)
        songSheet(m)
        assertFalse("${menu.items}", DELETE in menu.items)
    }

    private companion object {
        const val W = 720
        const val H = 1280
        const val SDK = 35
        const val FRAME = 16L
        const val SETTLE = 1000L
        const val MAX_FRAMES = 200
        const val X = 360f
        const val HALF = 0.5f
        const val QUERY = "name"
    }
}
