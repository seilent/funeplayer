package net.seilent.funeplayer.client

import android.os.Bundle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Wire
import net.seilent.funeplayer.wire.writeQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.FileNotFoundException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProviderBusyTest {
    private fun args(q: Query) = Bundle().apply { putByteArray(Wire.QUERY, Wire.bytes { writeQuery(q) }) }

    @Test
    fun aBusyQueryAnswersAnEmptyCursorWithTheBusyExtra() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val uri = Wire.pages(AUTHORITY, rig.client.library.generation.value)
        val songs = args(Query.Rows(Listing.Songs, 0, 5))
        side.fake.busyNext("index busy")
        rig.provider.query(uri, null, songs, null).use { c ->
            assertEquals(0, c.count)
            assertEquals("index busy", c.extras.getString(Wire.BUSY))
            assertFalse(c.extras.containsKey(Wire.EXPIRED))
        }
        rig.provider.query(uri, null, songs, null).use { c ->
            assertEquals(1, c.count)
            assertFalse(c.extras.containsKey(Wire.BUSY))
        }
    }

    @Test
    fun aBusyArtReadThrowsTheBusyFileNotFound() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        val ref = checkNotNull(c.library.view().page(Listing.Albums, 0, 100).rows.firstNotNullOfOrNull { it.art }) { "an album with art" }
        val uri = Wire.art(AUTHORITY, c.library.generation.value, ref, SIDE)
        side.fake.busyNext("art busy")
        val e = runCatching { rig.provider.openAssetFile(uri, READ) }.exceptionOrNull()
        assertTrue("$e", e is FileNotFoundException && Wire.busyOf(e.message) == "art busy")
        assertNotNull(rig.provider.openAssetFile(uri, READ)?.also { it.close() })
    }

    private companion object {
        const val SIDE = 64
        const val READ = "r"
    }
}
