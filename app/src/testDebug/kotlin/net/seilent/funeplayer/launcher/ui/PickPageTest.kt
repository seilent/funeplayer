package net.seilent.funeplayer.launcher.ui

import android.graphics.Bitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import net.seilent.funekit.artist.PickLink
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.motion.Overlay
import net.seilent.funekit.screens.host.TypedAsk
import net.seilent.funeplayer.client.Photos
import net.seilent.funeplayer.settings.GalleryRead
import net.seilent.funeplayer.settings.SettingsActs
import net.seilent.funeplayer.ui.settings.ActSheet
import net.seilent.funeplayer.ui.settings.ArtTarget
import net.seilent.funeplayer.ui.settings.SettingsAct
import net.seilent.funeplayer.ui.settings.SettingsInfo
import net.seilent.funeplayer.ui.settings.SettingsSource
import net.seilent.funeplayer.ui.settings.sourceSheet
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.ArtRow
import net.seilent.funeplayer.wire.ArtUse
import net.seilent.funeplayer.wire.ArtView
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.PhotoCredit
import net.seilent.funeplayer.wire.PhotoRef
import net.seilent.funeplayer.wire.PickOffer
import net.seilent.funeplayer.wire.PickWindow
import net.seilent.funeplayer.wire.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PickPageTest {
    private val sheets = mutableListOf<ActSheet>()

    class PickPhotos(
        private val artists: Answer.PickFor,
        private val picks: List<ArtRow> = emptyList(),
        private val linkReply: Reply.Offers = Reply.Offers(0, emptyList()),
        private val previews: Map<Int, ByteArray> = emptyMap(),
        private val browseGate: CompletableDeferred<Long>? = null,
    ) : Photos {
        val asked = mutableListOf<Photos.Ask>()
        val stopped = mutableListOf<Long>()
        val keys = mutableListOf<String>()
        val undone = mutableListOf<ArtRow>()
        val linked = mutableListOf<Pair<String, String>>()
        val blocked = mutableListOf<Pair<PhotoRef, Boolean>>()
        override val on = MutableStateFlow(true)
        override val revision = MutableStateFlow(0L)
        override val art = MutableStateFlow(ArtView())
        override val browsing = MutableStateFlow(Item.BrowseState(0, 0))

        override suspend fun ref(ask: Photos.Ask): PhotoRef? = null

        override suspend fun bytes(ref: PhotoRef, w: Int, h: Int): ByteArray? = null

        override suspend fun credits(): List<PhotoCredit> = emptyList()

        override suspend fun setOn(on: Boolean) {}

        override suspend fun block(ref: PhotoRef, wrong: Boolean): String? {
            blocked += ref to wrong
            return null
        }

        override suspend fun unblock(row: ArtRow) {}

        override suspend fun lists() = Answer.ArtLists(emptyList(), picks)

        override suspend fun setSources(order: List<String>, on: List<String>) {}

        override suspend fun setKey(key: String) {
            keys += key
        }

        override suspend fun clear(source: String?): Int = 0

        override suspend fun usage() = Answer.ArtUsage(ArtUse(0, 0), emptyMap())

        override suspend fun pickFor(ask: Photos.Ask): Answer.PickFor {
            asked += ask
            return artists
        }

        override suspend fun browse(name: String, mbid: String?, px: Int, query: String): Long = browseGate?.await() ?: 0

        override suspend fun tiles(session: Long, from: Int) = Answer.Browse(emptyList(), emptyList(), true)

        override suspend fun tile(session: Long, n: Int): ByteArray? = null

        override suspend fun offer(session: Long, tile: Int, name: String) = Reply.Offers(0, emptyList())

        override suspend fun gallery(file: String, name: String) = Reply.Offers(0, emptyList())

        override suspend fun link(text: String, name: String): Reply.Offers {
            linked += text to name
            return linkReply
        }

        override suspend fun preview(offer: Long, n: Int): ByteArray? = previews[n]

        override suspend fun stop(id: Long) {
            stopped += id
        }

        override suspend fun pick(offer: Long, n: Int, window: PickWindow?, name: String, mbid: String?, library: Boolean) {}

        override suspend fun undoPick(row: ArtRow) {
            undone += row
        }

        override suspend fun tryAgain(row: ArtRow) {}
    }

    private fun acts(photos: Photos) = SettingsActs(
        run = { b -> runBlocking { b() } },
        library = { null },
        info = { SettingsInfo() },
        open = { sheets += it; null },
        tree = {},
        grant = { _, _ -> },
        home = {},
        access = {},
        donate = {},
        photos = { photos },
    )

    @Test
    fun noPhotoAndTwoArtistsPickImageListsThem() {
        val photos = PickPhotos(Answer.PickFor(listOf("Ado", "Eve"), listOf("", MBID)))
        val a = acts(photos)
        assertTrue(a.held(null, Photos.Ask.Track(7), "Ado, Eve"))
        val first = sheets.single()
        assertEquals("Ado, Eve", first.title)
        assertEquals(listOf("pick image"), first.items)
        a.picked(first, 0)
        assertEquals("two artists open the chooser", listOf("Ado", "Eve"), sheets.last().items)
        assertEquals(listOf(true, true), sheets.last().mixed)
        a.picked(sheets.last(), 1)
        assertEquals("Eve", sheets.last().title)
        assertEquals(listOf("paste link", "browse", "from gallery"), sheets.last().items)
        assertEquals(listOf<Photos.Ask>(Photos.Ask.Track(7)), photos.asked)
    }

    @Test
    fun aPickedPhotoUndoesItsPickAndPicksAgain() {
        val row = ArtRow("Utada Hikaru", "gallery", "name:utada hikaru", 6, "image")
        val photos = PickPhotos(Answer.PickFor(listOf("Utada Hikaru"), listOf("")), listOf(row.copy(name = "Ado", key = "name:ado"), row.copy(key = MBID), row))
        val a = acts(photos)
        val ref = PhotoRef("fetch pick:name:utada hikaru 9", 0x5EC5, "Utada Hikaru", "gallery", "", "", picked = true)
        assertTrue(a.held(ref, Photos.Ask.Track(7), "Utada Hikaru"))
        val sh = sheets.single()
        assertEquals(listOf("gallery", "block image", "pick image", "undo pick", "art credits"), sh.items)
        a.picked(sh, sh.items.indexOf("undo pick"))
        assertEquals("undo pick takes the row of the shown entry", listOf(row), photos.undone)
        a.picked(sh, sh.items.indexOf("pick image"))
        assertEquals("Utada Hikaru", sheets.last().title)
        assertEquals(listOf("paste link", "browse", "from gallery"), sheets.last().items)
    }

    @Test
    fun aPastedMusicBrainzLinkOffersAnArtistPick() {
        val artist = Reply.Offers(4, listOf(PickOffer("artist", "musicbrainz", "宇多田ヒカル", 0, 0, null, null)))
        val photos = PickPhotos(Answer.PickFor(listOf("Utada Hikaru"), listOf("")), linkReply = artist)
        val asks = mutableListOf<TypedAsk>()
        val got = mutableListOf<Triple<ArtTarget, Reply.Offers?, Boolean>>()
        val a = SettingsActs(
            run = { b -> runBlocking { b() } },
            library = { null },
            info = { SettingsInfo() },
            open = { sheets += it; Overlay(OverKind.Sheet) },
            tree = {},
            grant = { _, _ -> },
            home = {},
            access = {},
            donate = {},
            photos = { photos },
            offered = { _, t, r, b -> got += Triple(t, r, b) },
            typed = { asks += it; true },
        )
        assertTrue(a.held(null, Photos.Ask.Track(7), "Utada Hikaru"))
        a.picked(sheets.last(), 0)
        assertEquals(listOf("paste link", "browse", "from gallery"), sheets.last().items)
        a.picked(sheets.last(), 0)
        val ask = asks.single()
        assertEquals("paste link", ask.title)
        assertTrue(ask.takes(LINK))
        ask.done(" $LINK ")
        assertEquals("the link is offered under the held artist", listOf(LINK to "Utada Hikaru"), photos.linked)
        assertEquals(listOf(Triple(ArtTarget("Utada Hikaru", null, true), artist, false)), got)
        assertEquals(listOf("loading", "cancel"), sheets.last().items)
    }

    @Test
    fun theKeysSheetTakesTheBlockVerbsOfTheShownPhoto() {
        val photos = PickPhotos(Answer.PickFor(emptyList(), emptyList()))
        val a = acts(photos)
        val ref = PhotoRef("fetch name:utada hikaru 5", 0x5EC5, "Utada Hikaru", "commons", "Jane Doe", "", wrong = true)
        val verbs = a.keyArt(ref)
        assertEquals(listOf("block image", "wrong artist"), verbs.map { it.word })
        verbs[1].act()
        assertEquals(listOf(ref to true), photos.blocked)
        assertTrue(a.keyArt(ref.copy(card = true)).isEmpty())
        assertTrue(a.keyArt(null).isEmpty())
    }

    @Test
    fun aPickPopsThePickAndTheBrowsePageUnderIt() {
        val t = ArtTarget("Ado", null, true)
        val under = Screen.Settings(1)
        val browse = Screen.ArtBrowse(2, t)
        val pick = Screen.ArtPick(3, t, 9, emptyList(), true)
        assertEquals("a pick pops both pages", setOf(pick, browse), pickLeaves(listOf(under, browse, pick), pick))
        val direct = pick.copy(browse = false)
        assertEquals(setOf<Screen>(direct), pickLeaves(listOf(under, browse, direct), direct))
        val other = Screen.ArtBrowse(2, ArtTarget("Eve", null, true))
        assertEquals(setOf<Screen>(pick), pickLeaves(listOf(under, other, pick), pick))
    }

    @Test
    fun aHoldOnAPlaceholderArtistIsNotTaken() {
        val photos = PickPhotos(Answer.PickFor(emptyList(), emptyList()))
        val a = acts(photos)
        assertFalse("a hold with no artists is not taken", a.held(null, Photos.Ask.Track(7), "Unknown Artist"))
        assertFalse(a.held(null, Photos.Ask.Track(7), " "))
        assertTrue(sheets.isEmpty())
        assertTrue(photos.asked.isEmpty())
    }

    @Test
    fun aGalleryFileThatIsNoImageToastsNotAnImage() {
        val photos = PickPhotos(Answer.PickFor(listOf("Utada Hikaru"), listOf("")))
        val got = mutableListOf<Triple<ArtTarget, Reply.Offers?, Boolean>>()
        val a = SettingsActs(
            run = { b -> runBlocking { b() } },
            library = { null },
            info = { SettingsInfo() },
            open = { sheets += it; Overlay(OverKind.Sheet) },
            tree = {},
            grant = { _, _ -> },
            home = {},
            access = {},
            donate = {},
            photos = { photos },
            gallery = { GalleryRead.Staged.NotImage },
            offered = { _, t, r, b -> got += Triple(t, r, b) },
        )
        assertTrue(a.held(null, Photos.Ask.Track(7), "Utada Hikaru"))
        a.picked(sheets.last(), 0)
        a.picked(sheets.last(), sheets.last().items.indexOf("from gallery"))
        assertEquals(
            "a gallery file that is no image toasts not an image",
            listOf(Triple(ArtTarget("Utada Hikaru", null, true), Reply.Offers(0, emptyList(), PickLink.NOT_IMAGE), false)),
            got,
        )
    }

    @Test
    fun aPreviewThatWillNotReadRefusesAndAnArtistWithNoPhotoShowsBlank() {
        val photos = PickPhotos(Answer.PickFor(emptyList(), emptyList()), previews = mapOf(1 to png()))
        val both = Reply.Offers(4, listOf(ARTIST, IMAGE))
        val views = checkNotNull(runBlocking { pickViews(photos, both, Dispatchers.Unconfined) })
        assertEquals(2, views.size)
        assertEquals("an artist with no photo shows blank", 1, views[0].image.width)
        assertNull(refusal(both, views))
        assertNull(offerUnshown(both, views))
        val image = Reply.Offers(5, listOf(IMAGE))
        val none = runBlocking { pickViews(photos, image, Dispatchers.Unconfined) }
        assertNull("an image whose preview will not read is never shown blank", none)
        assertEquals(PickLink.UNREACHABLE, refusal(image, none))
        assertEquals("an offer with no views stops", 5L, offerUnshown(image, none))
        assertNull(offerUnshown(Reply.Offers(6, emptyList(), PickLink.UNSUPPORTED), null))
        assertEquals(PickLink.UNSUPPORTED, refusal(Reply.Offers(6, emptyList(), PickLink.UNSUPPORTED), null))
    }

    @Test
    fun aBrowseStoppedBeforeItsIdCameBackStopsThatId() {
        val gate = CompletableDeferred<Long>()
        val photos = PickPhotos(Answer.PickFor(emptyList(), emptyList()), browseGate = gate)
        runBlocking {
            val run = BrowseRun(photos, this, ArtTarget("Ado", null, true), PX, {}, Dispatchers.Unconfined)
            run.start("")
            yield()
            run.stop()
            gate.complete(SESSION)
            coroutineContext.job.children.toList().joinAll()
            assertEquals("a browse stopped before its id came back stops that id", listOf(SESSION), photos.stopped)
            assertEquals(0L, run.session)
        }
    }

    @Test
    fun aKeyEntryWithNothingTypedChangesNothingAndClearKeyClearsIt() {
        val photos = PickPhotos(Answer.PickFor(emptyList(), emptyList()))
        val asks = mutableListOf<TypedAsk>()
        val a = SettingsActs(
            run = { b -> runBlocking { b() } },
            library = { null },
            info = { SettingsInfo() },
            open = { sheets += it; null },
            tree = {},
            grant = { _, _ -> },
            home = {},
            access = {},
            donate = {},
            photos = { photos },
            typed = { asks += it; true },
        )
        a.act(SettingsAct.AskKey("fanart.tv key"))
        val ask = asks.single()
        assertEquals("an empty key entry is refused", 1, ask.min)
        ask.done("  ")
        assertTrue("done with nothing typed changes nothing", photos.keys.isEmpty())
        ask.done(" k1 ")
        a.act(SettingsAct.ClearKey)
        assertEquals("clear key clears the stored key", listOf("k1", ""), photos.keys)
    }

    @Test
    fun theKeyRowKeepsTheTypedEntryItOpens() {
        val asks = mutableListOf<TypedAsk>()
        val a = SettingsActs(
            run = { b -> runBlocking { b() } },
            library = { null },
            info = { SettingsInfo() },
            open = { sheets += it; null },
            tree = {},
            grant = { _, _ -> },
            home = {},
            access = {},
            donate = {},
            photos = { PickPhotos(Answer.PickFor(emptyList(), emptyList())) },
            typed = { asks += it; true },
        )
        val sh = sourceSheet(SettingsSource("fanarttv", "fanart.tv", true, false), 0, 1)
        assertFalse("the key row keeps the typed entry it opens", a.picked(sh, sh.items.indexOf("key")))
        assertEquals("fanart.tv key", asks.single().title)
    }

    @Test
    fun aPickPageLeftWithNoPickStopsItsOffer() {
        val t = ArtTarget("Ado", null, true)
        val pick = Screen.ArtPick(3, t, 9, emptyList(), true)
        val picked = mutableSetOf<Long>()
        assertEquals("a pick page left with no pick stops its offer", 9L, offerLeft(picked, pick))
        picked += pick.entry
        assertNull(offerLeft(picked, pick))
        assertTrue(picked.isEmpty())
        assertNull(offerLeft(picked, Screen.ArtBrowse(2, t)))
    }

    private fun png(): ByteArray = ByteArrayOutputStream().also { Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 0, it) }.toByteArray()

    private companion object {
        const val MBID = "b539e453-c4fe-47e3-8a07-8517eac74429"
        const val LINK = "https://musicbrainz.org/artist/$MBID"
        const val SESSION = 5L
        const val PX = 53
        const val W = 6
        const val H = 8
        val IMAGE = PickOffer("image", "commons", "A.jpg", W, H, null, null)
        val ARTIST = PickOffer("artist", "musicbrainz", "Ado", 0, 0, null, null)
    }
}
