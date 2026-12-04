package net.seilent.funeplayer.widget

import android.content.Intent
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.core.content.ContextCompat
import net.seilent.funeplayer.CoverActivity
import net.seilent.funeplayer.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoverLaunchTest {
    @get:Rule
    val seams = CoverSeamRule()

    private val ctx = RuntimeEnvironment.getApplication()

    @Test
    fun theCoverRuleTakesTheTrustedPresentationDisplayWithDecorationsOnly() {
        assertTrue(CoverSize.isCover(1, F12))
        assertFalse(CoverSize.isCover(Display.DEFAULT_DISPLAY, F12))
        assertFalse(CoverSize.isCover(1, PRESENTATION))
        assertFalse(CoverSize.isCover(VIRTUAL_ID, VIRTUAL))
    }

    @Test
    fun theDisplayOfADisplayContextIsThatDisplayAndTheCoverThere() {
        val id = ShadowDisplayManager.addDisplay(COVER_QUALIFIERS)
        val d = ctx.getSystemService(DisplayManager::class.java).getDisplay(id)
        shadowOf(d).setFlags(F12)
        val c = ctx.createDisplayContext(d)
        assertEquals(id, CoverLaunch.displayOf(c).displayId)
        assertTrue(CoverLaunch.onCover(c))
        val a = Robolectric.buildActivity(CoverActivity::class.java).create().get()
        assertEquals(Display.DEFAULT_DISPLAY, ContextCompat.getDisplayOrDefault(a).displayId)
        assertFalse(CoverLaunch.onCover(a))
        assertFalse(CoverLaunch.onCover(ctx))
    }

    @Test
    fun theCoverAndMainIntentsCarryTheirComponentActionAndFlags() {
        val ask = CoverLaunch.cover(ctx, true)
        assertEquals(CoverActivity::class.java.name, ask.component?.className)
        assertEquals(CoverLaunch.NOW_PLAYING, ask.action)
        assertTrue(ask.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNull(CoverLaunch.cover(ctx, false).action)
        val main = CoverLaunch.main(ctx, true)
        assertEquals(MainActivity::class.java.name, main.component?.className)
        assertEquals(CoverLaunch.NOW_PLAYING, main.action)
        assertTrue(main.hasExtra(CoverLaunch.NO_FORWARD))
        assertTrue(main.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNull(CoverLaunch.main(ctx, false).action)
    }

    @Test
    fun theOptionsNameTheLaunchDisplayTheDefaultIncluded() {
        assertEquals(1, CoverLaunch.options(1).launchDisplayId)
        assertEquals(Display.DEFAULT_DISPLAY, CoverLaunch.options(Display.DEFAULT_DISPLAY).launchDisplayId)
    }

    private companion object {
        const val PRESENTATION = 8
        const val F12 = 2 or PRESENTATION or 64 or 128
        const val VIRTUAL_ID = 5
        const val VIRTUAL = 0
        const val COVER_QUALIFIERS = "w948dp-h1048dp"
    }
}
