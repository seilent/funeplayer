package net.seilent.funeplayer

import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Scheme
import net.seilent.funeplayer.ui.settings.Look
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class GrayStoredApp : FuneApp() {
    override fun onCreate() {
        prefs.write(mapOf(Look.BACKGROUND to "gray"))
        super.onCreate()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FuneAppSchemeTest {
    @Test
    @Config(application = FuneApp::class)
    fun nothingStoredSeedsTheBlackGroundBeforeAnyActivity() {
        val app = RuntimeEnvironment.getApplication()
        assertEquals("premise: the plain app", FuneApp::class.java, app.javaClass)
        assertNull("premise: no background is stored", (app as FuneApp).prefs.values.value[Look.BACKGROUND])
        assertEquals("nothing stored seeds the black ground before any activity", Scheme.Black, Ink.scheme)
    }

    @Test
    @Config(application = GrayStoredApp::class)
    fun aStoredGraySeedsTheGrayGroundBeforeAnyActivity() {
        assertTrue("premise: the app stored gray before its start", RuntimeEnvironment.getApplication() is GrayStoredApp)
        assertEquals("a stored gray seeds the gray ground before any activity", Scheme.Dark, Ink.scheme)
    }
}
