package net.seilent.funeplayer.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LookTest {
    @Test
    fun noStoredKeysReadAccentOffHue350TwentyFourHourPercentAndVolumeOffAndQuickplayOn() {
        assertEquals(Look(350, true, Clock.H24, false, false, true), Look.of(emptyMap()))
    }

    @Test
    fun eachStoredWordReadsItsValue() {
        val look = Look.of(
            mapOf(
                Look.ACCENT_OFF to "off",
                Look.ACCENT_HUE to "120",
                Look.CLOCK to "12h",
                Look.BATTERY_PERCENT to "on",
                Look.STATUS_VOLUME to "on",
                Look.QUICKPLAY to "off",
            ),
        )
        assertEquals(Look(120, false, Clock.H12, true, true, false), look)
        assertEquals(Clock.Off, Look.of(mapOf(Look.CLOCK to "off")).clock)
    }

    @Test
    fun aWordOutsideItsSetReadsTheDefaultAndAHueSnapsToTheGrid() {
        val bad = mapOf(Look.ACCENT_HUE to "abc", Look.CLOCK to "7h", Look.QUICKPLAY to "yes", Look.BATTERY_PERCENT to "1", Look.ACCENT_OFF to "", Look.STATUS_VOLUME to "On")
        assertEquals(Look(), Look.of(bad))
        assertEquals(0, Look.of(mapOf(Look.ACCENT_HUE to "355")).accentHue)
        assertEquals(350, Look.of(mapOf(Look.ACCENT_HUE to "-6")).accentHue)
        assertEquals(120, Look.of(mapOf(Look.ACCENT_HUE to "124")).accentHue)
    }

    @Test
    fun screenLockReadsOnOnlyFromOnAndAnyOtherWordAsOff() {
        assertFalse(Look.of(emptyMap()).lock)
        assertFalse(Look.of(mapOf(Look.SCREEN_LOCK to "yes")).lock)
        assertFalse(Look.of(mapOf(Look.SCREEN_LOCK to "off")).lock)
        assertTrue(Look.of(mapOf(Look.SCREEN_LOCK to "on")).lock)
    }

    @Test
    fun theBackgroundReadsBlackWhenMissingOrUnknownAndGrayFromGray() {
        assertTrue(Look.of(emptyMap()).black)
        assertTrue(Look.of(mapOf(Look.BACKGROUND to "black")).black)
        assertFalse(Look.of(mapOf(Look.BACKGROUND to "gray")).black)
        assertTrue(Look.of(mapOf(Look.BACKGROUND to "Gray")).black)
    }

    @Test
    fun gesturesReadOffWhenMissingAndTheirStoredWordOtherwise() {
        assertFalse(Look.of(emptyMap()).gestures)
        assertTrue(Look.of(mapOf(Look.GESTURES to "on")).gestures)
        assertFalse(Look.of(mapOf(Look.GESTURES to "off")).gestures)
    }
}
