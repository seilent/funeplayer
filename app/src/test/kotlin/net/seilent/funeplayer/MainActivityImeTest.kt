package net.seilent.funeplayer

import android.content.Intent
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [27], qualifiers = "w720dp-h1280dp-mdpi")
class MainActivityImeTest : ImeRig() {
    @Test
    fun theBarsAreAskedAgainWhenTheImeFallsAndNotWhenItRises() {
        val a = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)).setup().get()
        riseAndFall(a, a.bars)
    }
}
