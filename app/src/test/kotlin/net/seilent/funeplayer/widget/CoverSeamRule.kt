package net.seilent.funeplayer.widget

import net.seilent.funeplayer.FuneApp
import net.seilent.funeplayer.Resumed
import org.junit.rules.ExternalResource
import org.robolectric.RuntimeEnvironment

class CoverSeamRule : ExternalResource() {
    private val onCover = CoverLaunch.onCover
    private val displayId = CoverLaunch.displayId
    private val clock = CoverLaunch.clock

    override fun after() {
        CoverLaunch.onCover = onCover
        CoverLaunch.displayId = displayId
        CoverLaunch.clock = clock
        (RuntimeEnvironment.getApplication() as FuneApp).resumed = Resumed.None
    }
}
