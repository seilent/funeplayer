package net.seilent.funeplayer

import android.content.Intent
import net.seilent.funeplayer.widget.CoverLaunch
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [27], qualifiers = "w948dp-h1048dp-mdpi")
class CoverActivityImeTest : ImeRig() {
    @Test
    fun theCoverAsksForItsBarsAgainWhenTheImeFallsAndNotWhenItRises() {
        CoverLaunch.onCover = { true }
        val a = Robolectric.buildActivity(CoverActivity::class.java, Intent(app, CoverActivity::class.java)).setup().get()
        riseAndFall(a, a.bars)
    }
}
