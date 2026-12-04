package net.seilent.funeplayer.launcher.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.seilent.funekit.api.Anchor
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.screens.host.PhoneSession
import net.seilent.funekit.screens.music.nowplaying.NpPicture
import net.seilent.funekit.screens.music.nowplaying.PhoneRepeat
import net.seilent.funekit.screens.music.nowplaying.PhoneTrack
import net.seilent.funeplayer.client.Photos
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.ArtRow
import net.seilent.funeplayer.wire.ArtUse
import net.seilent.funeplayer.wire.ArtView
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.PhotoCredit
import net.seilent.funeplayer.wire.PhotoRef
import net.seilent.funeplayer.wire.PickWindow
import net.seilent.funeplayer.wire.Reply
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtistBackdropTest {
    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private class FakePhotos(private val picture: ByteArray) : Photos {
        override val on = MutableStateFlow(true)
        override val revision = MutableStateFlow(0L)
        override val art = MutableStateFlow(ArtView())
        override val browsing = MutableStateFlow(Item.BrowseState(0, 0))
        val refs = mutableListOf<Photos.Ask>()
        val asked = mutableListOf<Triple<String, Int, Int>>()
        var answer: (Photos.Ask) -> PhotoRef? = { REF }
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun ref(ask: Photos.Ask): PhotoRef? {
            refs += ask
            return answer(ask)
        }

        override suspend fun bytes(ref: PhotoRef, w: Int, h: Int): ByteArray? {
            asked += Triple(ref.id, w, h)
            gate?.await()
            return picture
        }

        override suspend fun credits(): List<PhotoCredit> = emptyList()

        override suspend fun setOn(on: Boolean) {
            this.on.value = on
        }

        override suspend fun block(ref: PhotoRef, wrong: Boolean): String? = null

        override suspend fun unblock(row: ArtRow) {}

        override suspend fun lists() = Answer.ArtLists(emptyList(), emptyList())

        override suspend fun setSources(order: List<String>, on: List<String>) {}

        override suspend fun setKey(key: String) {}

        override suspend fun clear(source: String?): Int = 0

        override suspend fun usage() = Answer.ArtUsage(ArtUse(0, 0), emptyMap())

        override suspend fun pickFor(ask: Photos.Ask) = Answer.PickFor(emptyList(), emptyList())

        override suspend fun browse(name: String, mbid: String?, px: Int, query: String): Long = 0

        override suspend fun tiles(session: Long, from: Int) = Answer.Browse(emptyList(), emptyList(), true)

        override suspend fun tile(session: Long, n: Int): ByteArray? = null

        override suspend fun offer(session: Long, tile: Int, name: String) = Reply.Offers(0, emptyList())

        override suspend fun gallery(file: String, name: String) = Reply.Offers(0, emptyList())

        override suspend fun link(text: String, name: String) = Reply.Offers(0, emptyList())

        override suspend fun preview(offer: Long, n: Int): ByteArray? = null

        override suspend fun stop(id: Long) {}

        override suspend fun pick(offer: Long, n: Int, window: PickWindow?, name: String, mbid: String?, library: Boolean) {}

        override suspend fun undoPick(row: ArtRow) {}

        override suspend fun tryAgain(row: ArtRow) {}
    }

    private class Run(val photos: FakePhotos, val inputs: MutableStateFlow<BackdropInputs>, val photo: ArtistPhoto) {
        val shown: StateFlow<NpPicture?> get() = photo.picture
    }

    private val owner = Owner()
    private val player = MutableStateFlow(PlayerState(track = 7, playing = true))
    private val phone = MutableStateFlow<PhoneSession?>(null)

    @Before
    fun main() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun reset() = Dispatchers.resetMain()

    private fun jpeg(): ByteArray {
        val b = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private fun session(artist: String, title: String) =
        PhoneSession(PhoneTrack("Music", title, artist, "", true, false, 0, 0, 0, 1f, false, PhoneRepeat.Off, 0, 0, null), {}, skip = {})

    private fun TestScope.start(state: Lifecycle.State = Lifecycle.State.STARTED, w: Int = W, h: Int = H): Run {
        owner.registry.currentState = state
        val photos = FakePhotos(jpeg())
        val inputs = MutableStateFlow(BackdropInputs(photos, player, w, h, false))
        val work = StandardTestDispatcher(testScheduler)
        val photo = artistBackdrop(owner.lifecycle, backgroundScope, inputs, phone, {}, work)
        runCurrent()
        return Run(photos, inputs, photo)
    }

    @Test
    @Config(sdk = [27, 28, 35])
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    fun theOwnTracksPhotoIsASoftwarePicture() = runTest {
        val r = start()
        val p = checkNotNull(r.shown.value)
        assertEquals(listOf<Photos.Ask>(Photos.Ask.Track(7)), r.photos.refs)
        assertEquals(listOf(Triple(REF.id, W, H)), r.photos.asked)
        assertEquals(Bitmap.Config.ARGB_8888, p.image.asAndroidBitmap().config)
    }

    @Test
    fun theSameRefKeepsTheSamePictureAndFetchesNoBytes() = runTest {
        val r = start()
        val p = r.shown.value
        assertNotNull(p)
        r.photos.revision.value = 1
        runCurrent()
        player.value = PlayerState(track = 8, playing = true)
        runCurrent()
        assertEquals(3, r.photos.refs.size)
        assertEquals(1, r.photos.asked.size)
        assertSame(p, r.shown.value)
    }

    @Test
    fun noRefIsNoPictureAndOffAsksNothing() = runTest {
        val r = start()
        assertNotNull(r.shown.value)
        assertEquals(REF, r.photo.ref())
        r.photos.answer = { null }
        r.photos.revision.value = 1
        runCurrent()
        assertNull(r.shown.value)
        assertNull(r.photo.ref())
        r.photos.answer = { REF }
        r.photos.on.value = false
        runCurrent()
        assertEquals(2, r.photos.refs.size)
        assertNull(r.shown.value)
    }

    @Test
    fun aPlayingPhoneSessionOverAPausedPlayerAsksItsArtist() = runTest {
        player.value = PlayerState(track = 5, playing = false)
        phone.value = session("Mika", "Song")
        val r = start()
        assertEquals(listOf<Photos.Ask>(Photos.Ask.Artist("Mika")), r.photos.refs)
        assertNotNull(r.shown.value)
    }

    @Test
    fun aSizeChangeDuringAnAskAsksAtTheNewSizeOnly() = runTest {
        val gate = CompletableDeferred<Unit>()
        val r = start()
        r.photos.gate = gate
        r.photos.revision.value = 1
        r.photos.answer = { REF.copy(crc = 10) }
        runCurrent()
        r.inputs.value = r.inputs.value.copy(w = 720, h = 1280)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(Triple(REF.id, W, H), Triple(REF.id, W, H), Triple(REF.id, 720, 1280)), r.photos.asked)
        assertNotNull(r.shown.value)
    }

    @Test
    fun nothingIsAskedUntilStarted() = runTest {
        val r = start(Lifecycle.State.CREATED)
        assertEquals(0, r.photos.refs.size)
        owner.registry.currentState = Lifecycle.State.STARTED
        runCurrent()
        assertEquals(1, r.photos.refs.size)
        assertNotNull(r.shown.value)
    }

    @Test
    fun aPhoneArtistGoneWithTheSameTitleHoldsTheShownPhoto() = runTest {
        player.value = PlayerState()
        phone.value = session("Mika", "Song")
        val r = start()
        val p = r.shown.value
        assertNotNull(p)
        phone.value = session("", "Song")
        runCurrent()
        phone.value = session("", "")
        runCurrent()
        assertEquals(1, r.photos.refs.size)
        assertSame(p, r.shown.value)
        phone.value = session("", "Other")
        runCurrent()
        assertNull(r.shown.value)
    }

    @Test
    fun equalInputsWrittenAgainAskOnce() = runTest {
        val r = start()
        val p = r.shown.value
        repeat(20) {
            r.inputs.value = BackdropInputs(r.photos, player, W, H, false)
            runCurrent()
        }
        player.value = player.value.copy(anchor = Anchor(44100, 44100, 0, true, 0))
        runCurrent()
        assertEquals(1, r.photos.refs.size)
        assertSame(p, r.shown.value)
    }

    @Test
    fun aFailedAskDrawsNoPhotoAfterAShownOne() = runTest {
        val r = start()
        assertNotNull(r.shown.value)
        val throwing = object : Photos by r.photos {
            override suspend fun ref(ask: Photos.Ask): PhotoRef = REF.copy(crc = 10)

            override suspend fun bytes(ref: PhotoRef, w: Int, h: Int): ByteArray = throw IOException("gone")
        }
        r.inputs.value = r.inputs.value.copy(photos = throwing)
        runCurrent()
        assertNull(r.shown.value)
        r.inputs.value = r.inputs.value.copy(photos = r.photos)
        runCurrent()
        assertNotNull(r.shown.value)
        val garbage = object : Photos by r.photos {
            override suspend fun ref(ask: Photos.Ask): PhotoRef = REF.copy(crc = 11)

            override suspend fun bytes(ref: PhotoRef, w: Int, h: Int): ByteArray = byteArrayOf(1, 2, 3)
        }
        r.inputs.value = r.inputs.value.copy(photos = garbage)
        runCurrent()
        assertNull(r.shown.value)
    }

    private companion object {
        const val W = 1080
        const val H = 1920
        val REF = PhotoRef("card r0 artist 0123456789abcdef 700 1700000000 65535 65535", 9, "Mika", "commons", "Jane Doe", "")
    }
}
