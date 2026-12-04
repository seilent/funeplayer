package net.seilent.funeplayer.launcher.ui

import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.home.HomeInk
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.scale
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class HomeInkKeepTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Application = RuntimeEnvironment.getApplication()
    private val none = Insets(0, 0, 0, 0)
    private val window = Window(240, 320, 35, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)

    @Test
    fun aStatusFlipWithTheSameSubtitlesKeepsTheHomeInk() {
        val inks = mutableListOf<HomeInk>()
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(null, { null }, home, page, 0, false, {}, onInks = { i, _ -> inks += i })
                }
            }
        }
        rule.waitForIdle()
        val seen = inks.size
        val ink = inks.last()
        context.sendBroadcast(Intent(Intent.ACTION_TIME_TICK))
        shadowOf(Looper.getMainLooper()).idle()
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.waitForIdle()
        assertTrue("premise: the clock tick recomposes the launcher", inks.size > seen)
        assertSame("the home ink is kept", ink, inks.last())
    }
}
