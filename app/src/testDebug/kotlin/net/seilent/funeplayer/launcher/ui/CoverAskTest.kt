package net.seilent.funeplayer.launcher.ui

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.NpForm
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.MovePaint
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funekit.screens.eq.EqModel
import net.seilent.funekit.screens.host.musicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w948dp-h1048dp-mdpi")
class CoverAskTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val w = Window(COVER_W, COVER_H, SDK, none, none, none, none, none)
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private val eqMusic = MusicSource(
        fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics, fake.settings, fake.eq, fake.scrobbling,
    )
    private val page = scale(w, Nav.None, Surface.Page)
    private var ask by mutableLongStateOf(0L)
    private var shown by mutableStateOf(true)
    private lateinit var stack: PageStack<Screen>
    private lateinit var move: MovePaint

    private fun launcher(source: MusicSource? = music) {
        val home = scale(w, Nav.None, Surface.Home)
        val np = scale(w, Nav.None, Surface.NowPlaying)
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    if (shown) {
                        LauncherPages(
                            null, { null }, home, page, 0, false, {},
                            music = source?.let { m -> suspend { m } },
                            npScale = np,
                            cover = true,
                            npAsk = ask,
                            onMove = { move = it },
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

    private fun asked(stamp: Long) {
        rule.runOnUiThread { ask = stamp }
        settle()
        settle()
    }

    private fun play() = runBlocking {
        val id = fake.library.view().page(Listing.Songs, 0, 1).rows.first().id
        fake.player.play(listOf(id), 0, 0)
    }

    private fun handled(): Long = ViewModelProvider(rule.activity)[LauncherModels::class.java].npHandled

    private fun npEntries(): Int = stack.pages.count { it is Screen.Music && it.page == MusicPage.NowPlaying }

    private fun npOnTop(): Boolean = stack.phase == Phase.Rest && (stack.top as? Screen.Music)?.page == MusicPage.NowPlaying

    private fun sync() {
        if (rule.mainClock.currentTime < SystemClock.uptimeMillis()) rule.mainClock.advanceTimeBy(SystemClock.uptimeMillis() - rule.mainClock.currentTime)
        val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
        if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
    }

    private fun tap(x: Float, y: Float) {
        sync()
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
        settle()
    }

    private fun editedEntry() {
        rule.runOnUiThread { stack.push(Screen.Eq(stack.entry()), MoveKind.T3) }
        settle()
        val top = requireNotNull(stack.top as? Screen.Paged) { "the top is the eq page" }
        var y = 0
        rule.runOnUiThread {
            val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[top.entry] as EqModel
            val r = m.rows(m.pivot).indexOfFirst { it.key == "eq:RenamePreset" }
            if (r >= 0) y = px(page.board.page_contentTop, page.ppu) + m.tops(m.pivot)[r] + m.heights(m.pivot)[r] / 2
        }
        assertTrue("premise: the rename row is on the page", y > 0)
        tap(COVER_W / 2f, y.toFloat())
        assertEquals("premise: the rename entry is up", OverKind.Keyboard, stack.overlay?.kind)
        rule.onNode(hasSetTextAction()).performTextReplacement(HALL)
        settle()
    }

    private fun dialogRow(i: Int): Float {
        val pitch = px(Tok.settingsPitch, page.ppu)
        return px(Tok.contentTop, page.ppu) + i * pitch + pitch / 2f
    }

    @Test
    fun anAskWithTheOwnTrackPlayingOpensNowPlayingWithTheRingForm() {
        play()
        launcher()
        settle()
        asked(STAMP)
        assertTrue(npOnTop())
        assertEquals(NpForm.Ring, move.npForm)
        assertEquals(STAMP, handled())
    }

    @Test
    fun anAskWithTheHubOnTopOpensNowPlayingWithThePageForm() {
        play()
        launcher()
        settle()
        rule.runOnUiThread {
            val models = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages
            stack.push(Screen.Music(musicEntry(stack.entry(), MusicPage.Hub, MoveKind.T2, (stack.top as? Screen.Music)?.music, models)), MoveKind.T2)
        }
        settle()
        asked(STAMP)
        assertTrue(npOnTop())
        assertEquals(NpForm.Page, move.npForm)
    }

    @Test
    fun anAskWithNothingQueuedInAReadyLibraryIsDroppedAndALaterPlayOpensNothing() {
        launcher()
        settle()
        asked(STAMP)
        assertEquals(STAMP, handled())
        assertEquals(0, npEntries())
        play()
        settle()
        settle()
        assertEquals(0, npEntries())
    }

    @Test
    fun anAskWithNoMusicSourceIsDroppedAtOnce() {
        launcher(null)
        settle()
        asked(STAMP)
        assertEquals(STAMP, handled())
        assertNull(stack.top)
    }

    @Test
    fun anAskWithNowPlayingOnTopPushesNoSecondEntry() {
        play()
        launcher()
        settle()
        asked(STAMP)
        assertTrue(npOnTop())
        asked(STAMP + 1)
        assertEquals(1, npEntries())
        assertEquals(STAMP + 1, handled())
    }

    @Test
    fun anAskIsNotTakenAgainWhenTheCompositionComesBackAfterABackToHome() {
        play()
        launcher()
        settle()
        asked(STAMP)
        assertTrue(npOnTop())
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        settle()
        assertEquals(0, npEntries())
        rule.runOnUiThread { shown = false }
        settle()
        rule.runOnUiThread { shown = true }
        settle()
        settle()
        assertEquals(0, npEntries())
        assertEquals(STAMP, handled())
    }

    @Test
    fun anAskNotAboveTheHandledStampDoesNothing() {
        play()
        launcher()
        settle()
        asked(STAMP)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        settle()
        asked(STAMP - 1)
        assertEquals(0, npEntries())
        assertEquals(STAMP, handled())
    }

    @Test
    fun anAskOverAnEditedEntryOpensNowPlayingOnDiscard() {
        play()
        runBlocking { fake.eq.import(ROOM, AUTOEQ) }
        launcher(eqMusic)
        settle()
        editedEntry()
        asked(STAMP)
        assertTrue("premise: the ask waits on the dialog", handled() < STAMP && !npOnTop())
        tap(COVER_W / 2f, dialogRow(0))
        settle()
        assertTrue("discard opens now playing", npOnTop())
        assertEquals(STAMP, handled())
    }

    @Test
    fun aKeepOverAnEditedEntryEndsTheAskWithNothingOpened() {
        play()
        runBlocking { fake.eq.import(ROOM, AUTOEQ) }
        launcher(eqMusic)
        settle()
        editedEntry()
        asked(STAMP)
        assertTrue("premise: the ask waits on the dialog", handled() < STAMP && !npOnTop())
        tap(COVER_W / 2f, dialogRow(1))
        settle()
        assertEquals("keep ends the ask", STAMP, handled())
        assertEquals("nothing opens", 0, npEntries())
        assertEquals("the entry stays up", OverKind.Keyboard, stack.overlay?.kind)
    }

    @Test
    fun aLeftSwipeOnTheCoverHomePushesNothing() {
        launcher()
        settle()
        rule.onRoot().performTouchInput { swipeLeft() }
        settle()
        assertTrue(stack.pages.isEmpty())
        assertNull(stack.turn)
        assertFalse(stack.moving)
    }

    private companion object {
        const val COVER_W = 948
        const val COVER_H = 1048
        const val SDK = 35
        const val FRAME = 16L
        const val SETTLE = 1000L
        const val STAMP = 5000L
        const val ROOM = "Room One"
        const val HALL = "Hall"
        const val AUTOEQ = "Preamp: -3 dB\nFilter 1: ON PK Fc 1000 Hz Gain 2 dB Q 1.41\n"
    }
}
