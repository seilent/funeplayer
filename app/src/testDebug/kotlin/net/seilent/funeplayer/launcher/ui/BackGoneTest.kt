package net.seilent.funeplayer.launcher.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestCoroutineScheduler
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Row
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.scale
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funeplayer.npInline
import org.junit.Assert.assertEquals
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
class BackGoneTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val window = Window(W, H, SDK, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private val np = scale(window, Nav.None, Surface.NowPlaying)
    private val sched = TestCoroutineScheduler()
    private val fake = frozenFake(FakeSet.Demo, sched)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private lateinit var stack: PageStack<Screen>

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

    private fun rest() {
        var frames = 0
        while (stack.phase != Phase.Rest || stack.moving) {
            apply()
            rule.mainClock.advanceTimeByFrame()
            sync()
            assertTrue("the stack comes to rest", ++frames < MAX_FRAMES)
        }
        settle()
    }

    private fun launcher() {
        val apps = Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, music = suspend { music }, npScale = np) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        settle()
    }

    private fun albums(): List<Row> = runBlocking {
        val v = fake.library.view()
        v.page(Listing.Albums, 0, v.page(Listing.Albums, 0, 0).total).rows
    }

    private fun screen(p: MusicPage) = Screen.Music(MusicEntry(stack.entry(), p))

    private fun pages(): List<MusicPage?> = rule.runOnIdle { stack.pages.map { (it as? Screen.Music)?.page } }

    @Test
    fun aBackOverAnAlbumThatLeftTheLibraryLandsOnThePageUnderIt() {
        launcher()
        val (a, b) = albums()
        val gone = screen(MusicPage.Album(a.id))
        rule.runOnIdle { stack.reset(listOf(screen(MusicPage.Hub), gone, screen(MusicPage.Album(b.id)))) }
        rest()
        assertEquals("premise: the hub under two albums", listOf(MusicPage.Hub, MusicPage.Album(a.id), MusicPage.Album(b.id)), pages())
        fake.dropAtRescan(a.id)
        runBlocking { fake.library.rescan() }
        sched.advanceUntilIdle()
        assertNull("premise: the rescan drops the covered album", runBlocking { fake.library.view().indexOf(Listing.Albums, Kind.Album, a.id) })
        repeat(READ_SETTLES) { settle() }
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rest()
        assertEquals(
            "the back passes over the covered album that left the library (funeOS player/ui/app.cpp App::pop_page :7146-7147, :7163, v0.4.5)",
            listOf(MusicPage.Hub),
            pages(),
        )
    }

    private companion object {
        const val W = 720
        const val H = 1280
        const val SDK = 35
        const val SETTLE = 1000L
        const val MAX_FRAMES = 200
        const val READ_SETTLES = 3
    }
}
