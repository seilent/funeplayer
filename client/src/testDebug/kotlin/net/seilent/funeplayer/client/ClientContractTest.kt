package net.seilent.funeplayer.client

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withTimeout
import net.seilent.funekit.api.ApiContract
import net.seilent.funekit.api.Caps
import net.seilent.funekit.api.Edge
import net.seilent.funekit.api.EngineSubject
import net.seilent.funekit.api.Subject
import net.seilent.funekit.api.Wait
import net.seilent.funekit.fake.FakeSet
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClientContractTest : ApiContract() {
    override fun TestScope.open(edge: Edge): Subject {
        val side = startPlayer(FakeSet.valueOf(edge.name), START, LATENCY)
        val c = connect(side).client
        return Subject(
            player = c.player,
            library = c.library,
            quickplay = c.quickplay,
            favorites = c.favorites,
            playlists = c.playlists,
            lyrics = c.lyrics,
            leaseMs = LEASE,
            elapsedNanos = clock(),
            failNextScan = { side.native.failNextScan() },
            built = { side.native.rowsBuilt },
            loads = { side.native.pageLoads },
            imageSide = { pngSide(it) },
            wait = VIRTUAL,
            caps = Caps(outcomes = true, eqCap = side.fake.eqCap, eqStages = true, renames = true, eqRename = true),
            engine = EngineSubject(
                settings = c.settings,
                brokenTrack = trackOf(side.fake, "Worn Groove"),
                resampledTrack = trackOf(side.fake, "Room 1"),
                plainTrack = trackOf(side.fake, "Lantern One"),
                loseOutput = { side.native.loseOutput() },
                routeTimeout = { side.native.routeTimeout() },
                xrun = { side.native.xrun() },
                attachDac = { side.native.attachDac(it) },
                detachDac = { side.native.detachDac() },
                attachDopDac = { side.native.attachDac(it, true) },
                modes = c.modes,
                scanCounts = true,
            ),
            eq = c.eq,
            scrobbling = c.scrobbling,
            busy = { side.fake.busyNext(it) },
            correction = c.correction,
        )
    }

    private companion object {
        const val START = 1L
        const val LATENCY = 1L
        const val WAIT_MS = 60_000L
        val VIRTUAL = object : Wait {
            override suspend fun <T> within(block: suspend () -> T): T = withTimeout(WAIT_MS) { block() }
        }
    }
}
