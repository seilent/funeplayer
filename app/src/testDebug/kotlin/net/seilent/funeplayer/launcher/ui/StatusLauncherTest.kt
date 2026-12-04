package net.seilent.funeplayer.launcher.ui

import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.StatusState
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.ui.settings.Clock
import net.seilent.funeplayer.ui.settings.Look
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class StatusLauncherTest : VolumeRig() {
    private val zone = TimeZone.getDefault()
    private var status: StatusState? = null

    @After
    fun zoneBack() = TimeZone.setDefault(zone)

    private fun prefs() = Prefs.of(rule.activity)

    private fun start(vararg change: Pair<String, String>) {
        if (change.isNotEmpty()) prefs().write(mapOf(*change))
        launcher(onStatus = { status = it })
    }

    private fun shown(): StatusState = status!!

    private fun pick(vararg change: Pair<String, String>) {
        rule.runOnUiThread { prefs().write(mapOf(*change)) }
        settle()
    }

    private fun broadcast(action: String, stream: Int) {
        rule.activity.application.sendBroadcast(Intent(action).putExtra(STREAM_TYPE, stream))
        shadowOf(Looper.getMainLooper()).idle()
        settle()
    }

    private fun afternoon() {
        val h = Calendar.getInstance(TimeZone.getTimeZone("UTC")).get(Calendar.HOUR_OF_DAY)
        TimeZone.setDefault(TimeZone.getTimeZone(String.format(Locale.ROOT, "GMT%+03d:00", AFTERNOON - h)))
    }

    @Test
    fun statusVolumeShowsTheLevelFromTheStartNoneUnderThePlateTheNewOneAfterItAndNoneWithTheRowOff() {
        val seen = mutableListOf<Pair<Int, Boolean>>()
        setIndex(START)
        prefs().write(mapOf(Look.STATUS_VOLUME to "on"))
        launcher(onStatus = {
            status = it
            seen += it.volume to (stack.overlay?.kind == OverKind.Volume)
        })
        assertEquals("the first frame draws the level", pct(START), seen.first().first)
        playing()
        toNp()
        press()
        until("the key opens the plate") { up() }
        frame()
        assertTrue("premise: the key stepped the stream", index() > START)
        assertEquals("no number under the plate", -1, shown().volume)
        val t0 = now()
        while (stack.overlay != null && now() < t0 + goneAfter() + PAST) frame()
        assertNull("premise: the plate closed", stack.overlay)
        settle()
        val closed = seen.indexOfLast { it.second } + 1
        assertTrue("premise: a frame after the plate is recorded", closed in 1 until seen.size)
        assertEquals("the first frame after the plate draws the new level", pct(), seen[closed].first)
        assertEquals(pct(), shown().volume)
        pick(Look.STATUS_VOLUME to "off")
        assertEquals("no number with the row off", -1, shown().volume)
        setIndex(START)
        settle()
        val off = seen.size
        pick(Look.STATUS_VOLUME to "on")
        assertEquals("the row turned on draws the level read then", pct(START), seen.drop(off).first { it.first != -1 }.first)
    }

    @Test
    fun aVolumeBroadcastForTheMusicStreamReadsTheNewLevelAndOneForAnotherStreamBuildsNoStatus() {
        setIndex(START)
        start(Look.STATUS_VOLUME to "on")
        val first = shown()
        assertEquals(pct(START), first.volume)
        setIndex(START + STEP)
        settle()
        assertSame("premise: a new index alone reaches no receiver here", first, shown())
        broadcast(VOLUME_CHANGED, AudioManager.STREAM_RING)
        assertSame("another stream builds no status", first, shown())
        broadcast(VOLUME_CHANGED, AudioManager.STREAM_MUSIC)
        assertEquals(pct(START + STEP), shown().volume)
    }

    @Test
    fun aStreamDevicesBroadcastForTheMusicStreamReadsTheNewLevel() {
        setIndex(START)
        start(Look.STATUS_VOLUME to "on")
        assertEquals(pct(START), shown().volume)
        setIndex(START + STEP)
        settle()
        assertEquals("premise: a new index alone reaches no receiver here", pct(START), shown().volume)
        broadcast(STREAM_DEVICES_CHANGED, AudioManager.STREAM_MUSIC)
        assertEquals(pct(START + STEP), shown().volume)
    }

    @Test
    fun theUsbDacsOwnVolumeReachesTheStatus() {
        setIndex(START)
        start(Look.STATUS_VOLUME to "on")
        runBlocking { fake.settings.update(fake.settings.sound.value.copy(output = Output.Usb)) }
        settle()
        runBlocking { fake.settings.setVolumePercent(DAC_PCT) }
        settle()
        assertEquals("premise: the dac holds the set percent", DAC_PCT, fake.settings.sound.value.volumePct)
        assertEquals(DAC_PCT, shown().volume)
    }

    @Test
    fun aClockPickRedrawsTheClockBeforeAnyTickAndBatteryPercentReachesTheStatus() {
        afternoon()
        start()
        val at24 = System.currentTimeMillis()
        assertTrue("premise: the clock shows, ${shown().clock}", shown().clock.isNotEmpty())
        assertEquals(clockText(at24, Clock.H24).substringBefore(':'), shown().clock.substringBefore(':'))
        val before = System.currentTimeMillis()
        pick(Look.CLOCK to "12h")
        val after = System.currentTimeMillis()
        val h12 = setOf(clockText(before, Clock.H12), clockText(after, Clock.H12))
        assertFalse("premise: 12h differs from 24h at this hour", clockText(before, Clock.H24) in h12)
        assertTrue("the 12h clock with no tick, ${shown().clock} in $h12", shown().clock in h12)
        assertFalse("premise: percent is off by default", shown().percent)
        pick(Look.BATTERY_PERCENT to "on")
        assertTrue(shown().percent)
    }

    companion object {
        const val START = 5
        const val STEP = 3
        const val PAST = 100L
        const val DAC_PCT = 40
        const val AFTERNOON = 14
        const val STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        const val STREAM_DEVICES_CHANGED = "android.media.STREAM_DEVICES_CHANGED_ACTION"
    }
}
