package net.seilent.funeplayer.launcher.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.scale
import net.seilent.funekit.api.Settings
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.Outputs
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.settings.CountingAsker
import net.seilent.funeplayer.settings.DacInfo
import net.seilent.funekit.screens.music.MusicSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class UsbAskHostTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val window = Window(A105_W, A105_H, SDK, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private val fake = frozenFake(FakeSet.Main)
    private val asking = MutableStateFlow(Outputs(listOf(Output.System, Output.Usb), dac = "Demo DAC", asks = true))
    private val settings = object : Settings by fake.settings {
        override val outputs: StateFlow<Outputs> = asking
    }
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics, settings, fake.eq, fake.scrobbling)
    private val rec = DacInfo("/dev/bus/usb/001/002", VENDOR, PRODUCT, "Demo DAC", records = true, permission = false)

    private fun launcher(asker: CountingAsker, cover: Boolean = false): () -> PageStack<Screen> {
        runBlocking { fake.settings.update(fake.settings.sound.value.copy(output = Output.Usb)) }
        var stack: PageStack<Screen>? = null
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(null, { null }, home, page, 0, false, {}, music = { music }, cover = cover, usbAsker = asker, onStack = { stack = it })
                }
            }
        }
        rule.waitForIdle()
        return { requireNotNull(stack) }
    }

    private fun resume() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
    }

    @Test
    fun aResumeOnHomeAsksTheUsbPermissionOncePerAttachAndNothingElse() {
        val asker = CountingAsker(listOf(rec))
        val stack = launcher(asker)
        assertEquals(listOf(rec.name), asker.usbAsks)
        assertEquals(0, asker.micAsks)
        assertNull("no dialog of funeplayer's own over home", stack().overlay)
        resume()
        assertEquals("the same attach asks nothing", 1, asker.usbAsks.size)
        val replug = rec.copy(name = "/dev/bus/usb/001/003")
        asker.dacs = listOf(replug)
        resume()
        assertEquals(listOf(rec.name, replug.name), asker.usbAsks)
        assertEquals(0, asker.micAsks)
    }

    @Test
    fun aKeptDenialAsksNothingAtAResume() {
        rule.activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("denied " + rec.id, true).commit()
        val asker = CountingAsker(listOf(rec))
        launcher(asker)
        resume()
        assertEquals(emptyList<String>(), asker.usbAsks)
        assertEquals(0, asker.micAsks)
    }

    @Test
    fun theCoverCompositionAsksNothing() {
        val asker = CountingAsker(listOf(rec))
        launcher(asker, cover = true)
        resume()
        assertEquals(emptyList<String>(), asker.usbAsks)
        assertEquals(0, asker.micAsks)
    }

    private companion object {
        const val A105_W = 720
        const val A105_H = 1280
        const val SDK = 35
        const val VENDOR = 0x1234
        const val PRODUCT = 0x5678
        const val PREFS = "usb_ask"
    }
}
