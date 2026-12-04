package net.seilent.funeplayer.launcher.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import android.view.View
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Scheme
import net.seilent.funekit.px
import net.seilent.funekit.screens.host.IdleClock
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.ui.settings.Look
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class SaverLauncherTest : VolumeRig() {
    private val startMs = (Tok.settings_saverStart * MS_PER_S).toLong()
    private val returnMs = (Tok.settings_npReturn * MS_PER_S).toLong()
    private val fadeMs = Tok.motion_saverFade.toLong() + FRAME_SLACK_MS

    private fun asked(): Float = rule.runOnIdle { rule.activity.window.attributes.preferredRefreshRate }

    private fun saverOn() = Prefs.of(rule.activity).write(mapOf(Look.SAVER_MODE to "on"))

    private fun clock(): IdleClock = IdleClock(now()).also { it.resumed(true, now()) }

    private val saverKeys = SaverKeys()

    private fun media(action: Int, code: Int, repeat: Int = 0): Boolean {
        var used = false
        rule.runOnUiThread { used = saverKeys.key(KeyEvent(0L, now(), action, code, repeat)) }
        apply()
        return used
    }

    private fun seekMs(): Long = fake.player.state.value.anchor.ms(0L)

    private fun saverUp() {
        saverOn()
        val c = clock()
        launcher(idle = c, saverKeys = saverKeys)
        playing()
        toNp()
        c.stamp(now())
        frames(startMs)
        until("premise: the saver shows") { rule.activity.window.attributes.preferredRefreshRate == HZ }
        frames(fadeMs)
    }

    @Test
    fun theSaverShowsOverNowPlayingTenSecondsAfterTheLastInput() {
        saverOn()
        val c = clock()
        launcher(idle = c)
        playing()
        toNp()
        c.stamp(now())
        frames(startMs - EARLY_MS)
        assertEquals("no saver before its 10 s", 0f, asked())
        until("the saver shows on now playing at 10 s") { rule.activity.window.attributes.preferredRefreshRate == HZ }
    }

    @Test
    fun homeShowsNoSaverBeforeTheReturnAndTheSaverFollowsIt() {
        saverOn()
        val c = clock()
        launcher(idle = c)
        playing()
        c.stamp(now())
        frames(returnMs - EARLY_MS)
        assertEquals("no saver on home", 0f, asked())
        until("the return opens now playing") { stack.top?.let(::isNp) == true }
        frames(startMs - EARLY_MS)
        assertEquals("the saver waits its 10 s after the return", 0f, asked())
        until("the saver follows the return") { rule.activity.window.attributes.preferredRefreshRate == HZ }
    }

    @Test
    fun testBuildsStartWithSaverOff() {
        val c = clock()
        launcher(idle = c)
        playing()
        toNp()
        frames(LONG_MS)
        assertEquals("SAVER OFF by default in test builds", 0f, asked())
    }

    private fun shot(): Bitmap {
        apply()
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        return b
    }

    private fun dark(b: Bitmap): Int {
        val pixels = IntArray(b.width * b.height)
        b.getPixels(pixels, 0, b.width, 0, 0, b.width, b.height)
        return pixels.count { (it shr RED and BYTE) < BG_RED }
    }

    @Test
    fun aToastDrawsOverTheSaver() {
        saverOn()
        Prefs.of(rule.activity).write(mapOf(Look.BACKGROUND to "gray"))
        val c = clock()
        launcher(idle = c)
        playing()
        toNp()
        c.stamp(now())
        frames(startMs)
        until("premise: the saver shows") { rule.activity.window.attributes.preferredRefreshRate == HZ }
        assertEquals("premise: the saver opened on the gray ground", Scheme.Dark, Ink.scheme)
        frames(fadeMs)
        val before = dark(shot())
        rule.runOnUiThread { toastOf.show(now(), " ", " ") }
        until("premise: the toast holds") { toastOf.pos(now()) == 1f }
        frame()
        val b = shot()
        val after = dark(b)
        assertTrue("the toast's black scrim darkens the saver ground over its strip ($before px dark before it, $after after)", after - before >= b.width * px(Tok.toastHeight, page.ppu) / 2)
    }

    @Test
    fun aMediaNextTapUnderTheSaverSkipsWithTheSaverUp() {
        saverUp()
        val was = fake.player.state.value.index
        assertTrue("next is eaten", media(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT))
        assertTrue("its up is eaten", media(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_NEXT))
        until("the tap skips the track") { fake.player.state.value.index == was + 1 }
        frames(fadeMs)
        assertEquals("the saver stays", HZ, asked())
    }

    @Test
    fun aHeldMediaNextAndFastForwardUnderTheSaverSeekWithTheSaverUp() {
        saverUp()
        val was = fake.player.state.value.index
        val from = seekMs()
        assertTrue("next is eaten", media(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT))
        assertTrue("its repeat is eaten", media(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, 1))
        frames(HOLD_MS)
        assertTrue("its up is eaten", media(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_NEXT))
        until("the held next seeks forward") { seekMs() > from }
        assertEquals("a held next skips no track", was, fake.player.state.value.index)
        assertEquals("the saver stays through the held next", HZ, asked())
        val held = seekMs()
        assertTrue("fast forward is eaten", media(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
        frames(HOLD_MS)
        assertTrue("its up is eaten", media(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
        until("fast forward seeks forward") { seekMs() > held }
        assertEquals("fast forward skips no track", was, fake.player.state.value.index)
        assertEquals("the saver stays through fast forward", HZ, asked())
    }

    @Test
    fun theCoverShowsNoSaver() {
        saverOn()
        val c = clock()
        launcher(idle = c, cover = true)
        playing()
        toNp()
        frames(LONG_MS)
        assertEquals("no saver on the cover", 0f, asked())
    }

    companion object {
        const val EARLY_MS = 32L
        const val LONG_MS = 15_000L
        const val HOLD_MS = 1000L
        const val MS_PER_S = 1000f
        const val HZ = 60f
        const val FRAME_SLACK_MS = 100L
        const val RED = 16
        const val BYTE = 0xFF
        const val BG_RED = 0x11
    }
}
