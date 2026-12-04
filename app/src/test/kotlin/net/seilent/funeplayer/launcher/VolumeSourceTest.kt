package net.seilent.funeplayer.launcher

import android.media.AudioManager
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.ui.music.StreamVolume
import net.seilent.funeplayer.ui.music.VolumeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class Stream(var level: Int, val top: Int, val refuse: Boolean = false) : StreamVolume {
    val calls = mutableListOf<Triple<String, Int, Int>>()

    override fun index(): Int = level

    override fun max(): Int = top

    override fun adjust(direction: Int, flags: Int) {
        calls += Triple("adjust", direction, flags)
        if (refuse) throw SecurityException("do not disturb")
        level = (level + direction).coerceIn(0, top)
    }

    override fun set(index: Int, flags: Int) {
        calls += Triple("set", index, flags)
        if (refuse) throw SecurityException("do not disturb")
        level = index
    }
}

class VolumeSourceTest {
    private val fake = frozenFake(FakeSet.Demo)

    @Test
    fun theOwnedRouteStepsAndSetsOnTheNativeCurveAndReadsTheNextVolumePct() = runBlocking {
        val stream = Stream(5, 15)
        val src = VolumeSource(fake.settings, stream)
        assertFalse("the System route is Android's", src.owned)
        fake.settings.update(fake.settings.sound.value.copy(output = Output.Usb))
        assertTrue(src.owned)
        assertEquals(41, src.percent())
        assertEquals(5, src.stepPct())
        src.step(1)
        assertEquals(196, fake.settings.sound.value.volume)
        assertEquals(42, src.percent())
        src.step(1)
        assertEquals(202, fake.settings.sound.value.volume)
        assertEquals(47, src.percent())
        src.step(-1)
        assertEquals(42, src.percent())
        src.set(50)
        assertEquals(205, fake.settings.sound.value.volume)
        assertEquals(50, src.percent())
        assertTrue("the owned route never reaches the stream, ${stream.calls}", stream.calls.isEmpty())
    }

    @Test
    fun androidsPercentRoundsTheIndexOverTheMaxAndReadsOneHundredAtTheTop() {
        val fifteen = Stream(0, 15)
        val src = VolumeSource(fake.settings, fifteen)
        val at15 = listOf(0 to 0, 1 to 7, 7 to 47, 8 to 53, 14 to 93, 15 to 100)
        for ((i, p) in at15) {
            fifteen.level = i
            assertEquals("index $i of 15", p, src.percent())
        }
        val twentyFive = Stream(0, 25)
        val src25 = VolumeSource(null, twentyFive)
        val at25 = listOf(0 to 0, 1 to 4, 13 to 52, 24 to 96, 25 to 100)
        for ((i, p) in at25) {
            twentyFive.level = i
            assertEquals("index $i of 25", p, src25.percent())
        }
    }

    @Test
    fun androidsStepIsOneIndexWithNoFlagsAndTheSetRoundsThePercentToAnIndex() = runBlocking {
        val fifteen = Stream(7, 15)
        val src = VolumeSource(fake.settings, fifteen)
        src.step(1)
        src.step(-1)
        src.set(50)
        assertEquals(
            listOf(Triple("adjust", AudioManager.ADJUST_RAISE, 0), Triple("adjust", AudioManager.ADJUST_LOWER, 0), Triple("set", 8, 0)),
            fifteen.calls,
        )
        assertEquals(53, src.percent())
        val twentyFive = Stream(0, 25)
        val src25 = VolumeSource(null, twentyFive)
        src25.set(50)
        src25.set(100)
        assertEquals(listOf(Triple("set", 13, 0), Triple("set", 25, 0)), twentyFive.calls)
        assertEquals(100, src25.percent())
    }

    @Test
    fun theDragStrideOnAndroidsRouteIsTheCeilingOfOneHundredOverTheMax() {
        assertEquals(7, VolumeSource(null, Stream(0, 15)).stepPct())
        assertEquals(4, VolumeSource(null, Stream(0, 25)).stepPct())
    }

    @Test
    fun aDoNotDisturbRefusalKeepsTheLevel() = runBlocking {
        val stream = Stream(7, 15, refuse = true)
        val src = VolumeSource(null, stream)
        src.step(1)
        src.set(90)
        assertEquals(2, stream.calls.size)
        assertEquals(7, stream.level)
        assertEquals(47, src.percent())
    }
}
