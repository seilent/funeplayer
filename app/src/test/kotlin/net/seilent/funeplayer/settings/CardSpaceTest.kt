package net.seilent.funeplayer.settings

import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import net.seilent.funeplayer.ui.settings.CardSpace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import org.robolectric.shadows.StorageVolumeBuilder
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CardSpaceTest {
    private val app = RuntimeEnvironment.getApplication()
    private val sm = app.getSystemService(StorageManager::class.java)
    private val logs = mutableListOf<String>()

    private fun volume(id: String, path: File, uuid: String?, state: String = Environment.MEDIA_MOUNTED, removable: Boolean = true, primary: Boolean = !removable) {
        val v = StorageVolumeBuilder(id, path, id, Process.myUserHandle(), state)
            .setFsUuid(uuid)
            .setIsRemovable(removable)
            .setIsPrimary(primary)
            .build()
        shadowOf(sm).addStorageVolume(v)
    }

    private fun stats(path: File, freeMib: Long, totalMib: Long) {
        val free = (freeMib shl MIB_SHIFT) / ShadowStatFs.BLOCK_SIZE
        ShadowStatFs.registerStats(path, ((totalMib shl MIB_SHIFT) / ShadowStatFs.BLOCK_SIZE).toInt(), free.toInt(), free.toInt())
    }

    private fun read() = cardSpace(app) { logs += it }

    @Test
    fun aMountedRemovableVolumeReadsItsFreeAndTotalMib() {
        volume("public:179,1", CARD, UUID)
        stats(CARD, FREE, TOTAL)
        assertEquals(CardSpace(FREE, TOTAL), read())
        assertTrue(logs.isEmpty())
    }

    @Test
    fun aReadOnlyCardReadsToo() {
        volume("public:179,1", CARD, UUID, Environment.MEDIA_MOUNTED_READ_ONLY)
        stats(CARD, FREE, TOTAL)
        assertEquals(CardSpace(FREE, TOTAL), read())
    }

    @Test
    fun thePrimaryVolumeAloneIsNoCard() {
        val inside = Environment.getExternalStorageDirectory()
        volume("emulated;0", inside, null, removable = false)
        stats(inside, FREE, TOTAL)
        assertNull("the card is a removable volume", read())
    }

    @Test
    fun anUnmountedCardReadsNothing() {
        volume("public:179,1", CARD, UUID, Environment.MEDIA_UNMOUNTED)
        stats(CARD, FREE, TOTAL)
        assertNull(read())
    }

    @Test
    fun withTwoRemovableVolumesTheFirstIsTheCard() {
        val other = File("/storage/1A2B-3C4D")
        volume("public:179,1", CARD, UUID)
        volume("public:8,1", other, "1A2B-3C4D")
        stats(CARD, FREE, TOTAL)
        stats(other, 1, 2)
        assertEquals(CardSpace(FREE, TOTAL), read())
    }

    @Test
    @Config(sdk = [28])
    fun belowApi30TheCardRootsAtStorageUuidWhenThatPathMapsBackToIt() {
        volume("public:179,1", CARD, UUID)
        stats(CARD, FREE, TOTAL)
        assertEquals("below API 30 the card roots at /storage/<uuid>", CardSpace(FREE, TOTAL), read())
    }

    @Test
    @Config(sdk = [28])
    fun belowApi30AStoragePathOfAnotherVolumeGivesNoRoot() {
        volume("public:179,1", File("/mnt/media_rw/$UUID"), UUID)
        volume("emulated;1", CARD, "1A2B-3C4D", removable = false)
        stats(CARD, FREE, TOTAL)
        assertNull("/storage/<uuid> of another volume is no root", read())
    }

    @Test
    @Config(sdk = [28])
    fun belowApi30ARemovablePrimaryCardRootsAtTheExternalStorageDirectory() {
        val card = Environment.getExternalStorageDirectory()
        volume("public:179,1", card, null, primary = true)
        stats(card, FREE, TOTAL)
        assertEquals("a removable primary card reads through the external storage directory", CardSpace(FREE, TOTAL), read())
    }

    @Test
    @Config(sdk = [28])
    fun belowApi30ACardWithNoUuidHasNoRoot() {
        volume("public:179,1", CARD, null)
        stats(CARD, FREE, TOTAL)
        assertNull(read())
    }

    companion object {
        const val UUID = "0D44-85C1"
        const val FREE = 20480L
        const val TOTAL = 29696L
        const val MIB_SHIFT = 20
        val CARD = File("/storage/$UUID")
    }
}
