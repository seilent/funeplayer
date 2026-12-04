package net.seilent.funeplayer.launcher.ui

import android.os.SystemClock
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.stack.Turn
import net.seilent.funekit.scale
import net.seilent.funekit.api.Anchor
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.Row
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.host.npAtTurn
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.nowplaying.NowPlayingModel
import net.seilent.funekit.screens.music.nowplaying.NpInks
import net.seilent.funekit.screens.music.nowplaying.NpMeasure
import net.seilent.funekit.screens.music.nowplaying.NpShown
import net.seilent.funekit.screens.music.nowplaying.npNanosAt
import net.seilent.funekit.screens.music.nowplaying.npTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val TRACK = 7L
private const val DURATION = 180_000L
private const val RATE = 48000
private const val LATER = 65_000L

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class NpTurnTest {
    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(720, 1280, 35, none, none, none, none, none), Nav.None, Surface.NowPlaying)

    @Test
    fun aT8StartedWithNoModelChangeDrawsTheTimeAtItsStart() {
        val g = NpLayout(s)
        val density = Density(1f)
        val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
        val m = NowPlayingModel()
        val t0 = (SystemClock.uptimeMillis() / NowPlayingModel.TICK + 1) * NowPlayingModel.TICK
        val row = Row(TRACK, Kind.Song, "Slow Comet", "Amber Field", null, durationMs = DURATION)
        m.feed(PlayerState(queueSize = 1, index = 0, track = TRACK, playing = true, anchor = Anchor(0, RATE, npNanosAt(t0), true, DURATION)))
        m.sync(NpShown.of(listOf(row)), t0)
        val inks = NpInks(NpMeasure(g, TextMeasurer(fonts, density, LayoutDirection.Ltr), fonts, density, null), m)
        inks.prime(t0)
        val start = inks.shownTime(t0).t
        assertEquals("0:00", start.left)
        val t1 = t0 + LATER
        val drawer = Turn<Screen>(MoveKind.T4h, Screen.Drawer, null, true, at = t1)
        npAtTurn(drawer, inks, ::isNp)
        assertEquals("a turn with no now playing side primes nothing", start, inks.shownTime(t1).t)
        val np = Screen.Music(MusicEntry(1L, MusicPage.NowPlaying))
        npAtTurn(Turn(MoveKind.T8, np, null, true, at = t1), inks, ::isNp)
        val moved = inks.shownTime(t1).t
        assertEquals(npTimes(g, m, t1, npNanosAt(t1)), moved)
        assertEquals("1:05", moved.left)
        assertNotEquals(start.fill, moved.fill)
    }
}
