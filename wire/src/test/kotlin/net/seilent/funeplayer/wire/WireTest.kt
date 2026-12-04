package net.seilent.funeplayer.wire

import android.os.Parcel
import android.os.Parcelable
import net.seilent.funekit.api.Anchor
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.EngineEvent
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Page
import net.seilent.funekit.api.PlayFails
import net.seilent.funekit.api.PlayPrefs
import net.seilent.funekit.api.PlayThrough
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.Renamed
import net.seilent.funekit.api.Repeat
import net.seilent.funekit.api.ResumeMode
import net.seilent.funekit.api.Row
import net.seilent.funekit.api.ScanProgress
import net.seilent.funekit.api.ScrobbleService
import net.seilent.funekit.api.ScrobbleView
import net.seilent.funekit.api.TrackIds
import net.seilent.funekit.api.TrackInfo
import net.seilent.funekit.api.TrackSet
import net.seilent.funekit.api.engine.Crossfeed
import net.seilent.funekit.api.engine.EqAnswer
import net.seilent.funekit.api.engine.EqCurve
import net.seilent.funekit.api.engine.EqFilter
import net.seilent.funekit.api.engine.EqFilterType
import net.seilent.funekit.api.engine.EqLevels
import net.seilent.funekit.api.engine.EqPart
import net.seilent.funekit.api.engine.EqView
import net.seilent.funekit.api.engine.Format
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.Outputs
import net.seilent.funekit.api.engine.ReplayGain
import net.seilent.funekit.api.engine.Root
import net.seilent.funekit.api.engine.Sound
import net.seilent.funekit.api.engine.Tube
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WireTest {
    private fun <T> trip(v: T, write: Parcel.(T) -> Unit, read: Parcel.() -> T): T {
        val p = Parcel.obtain()
        try {
            p.write(v)
            p.setDataPosition(0)
            val back = p.read()
            assertEquals(v.toString(), 0, p.dataAvail())
            return back
        } finally {
            p.recycle()
        }
    }

    private fun <T> same(values: List<T>, write: Parcel.(T) -> Unit, read: Parcel.() -> T) {
        for (v in values) assertEquals(v, trip(v, write, read))
    }

    private fun <P : Parcelable> wrapped(v: P, creator: Parcelable.Creator<P>): P {
        val p = Parcel.obtain()
        try {
            v.writeToParcel(p, 0)
            p.setDataPosition(0)
            return creator.createFromParcel(p)
        } finally {
            p.recycle()
        }
    }

    @Test
    fun everyListingCrosses() = same(LISTINGS, { writeListing(it) }, { readListing() })

    @Test
    fun everyEventCrosses() = same(EVENTS, { writeEvent(it) }, { readEvent() })

    @Test
    fun rowsWithEveryFieldAndNoneCross() = same(ROWS, { writeRow(it) }, { readRow() })

    @Test
    fun pagesKeepTheirRevision() = same(
        listOf(Page(7L shl 32 or 3, 40, 1291, ROWS, 9L shl 32 or 5), Page(1, 0, 0, emptyList())),
        { writePage(it) },
        { readPage() },
    )

    @Test
    fun trackIdsAndInfoCross() {
        same(listOf(TrackIds(listOf(1, 2), 3, 4, listOf(5, 6, 7)), TrackIds(emptyList(), null, null, emptyList())), { writeTrackIds(it) }, { readTrackIds() })
        same(listOf(TrackInfo("Music/a/01 b.flac", listOf("album", "2019", "flac", "44100 hz")), TrackInfo("x", emptyList())), { writeTrackInfo(it) }, { readTrackInfo() })
    }

    @Test
    fun playerStateCarriesTheOrigin() = same(STATES, { writeState(it) }, { readState() })

    @Test
    fun soundRootsAndScanCross() {
        same(SOUNDS, { writeSound(it) }, { readSound() })
        same(listOf(Root(1, "content://tree/a", true), Root(2, "content://tree/b", false)), { writeRoot(it) }, { readRoot() })
        same(listOf(ScanProgress(true, 12, false), ScanProgress(false, 0, true, 3), ScanProgress(false, 9, false, 0, 4, 3, false)), { writeScan(it) }, { readScan() })
    }

    @Test
    fun everyCallCrosses() = same(CALLS, { writeCall(it) }, { readCall() })

    @Test
    fun everyReplyCrossesWithStaleAndExpired() {
        same(REPLIES, { writeReply(it) }, { readReply() })
        assertEquals(Reply.Expired(1L shl 32 or 2), trip<Reply>(Reply.Expired(1L shl 32 or 2), { writeReply(it) }, { readReply() }))
        assertEquals(Reply.Stale(5), trip<Reply>(Reply.Stale(5), { writeReply(it) }, { readReply() }))
    }

    @Test
    fun faultsAreAppendedAndCrossByOrdinal() {
        assertEquals(listOf("Argument", "State", "Busy", "Refused", "NoCard", "NoSpace", "Internal"), Fault.entries.map { it.name })
        for (f in Fault.entries) assertEquals(Reply.Failed(f, f.name), trip<Reply>(Reply.Failed(f, f.name), { writeReply(it) }, { readReply() }))
    }

    @Test
    fun everySealedKindHasARoundTripCase() {
        assertEquals(kinds(Call::class.java), CALLS.map { it.javaClass }.toSet())
        assertEquals(kinds(Item::class.java), ITEMS.map { it.javaClass }.toSet())
        assertEquals(kinds(Reply::class.java), REPLIES.map { it.javaClass }.toSet())
        assertEquals(kinds(Query::class.java), QUERIES.map { it.javaClass }.toSet())
        assertEquals(kinds(Answer::class.java) - Answer.Bytes::class.java, ANSWERS.map { it.javaClass }.toSet())
        assertEquals(kinds(EngineEvent::class.java), EVENTS.map { it.javaClass }.toSet())
        assertEquals(kinds(Listing::class.java), LISTINGS.map { it.javaClass }.toSet())
        assertEquals(kinds(ArtRef::class.java) - ArtRef.Track::class.java, ROWS.mapNotNull { it.art?.javaClass }.toSet())
        assertEquals(kinds(TrackSet::class.java), TRACKS.map { it.javaClass }.toSet())
    }

    private fun kinds(base: Class<*>): Set<Class<*>> = base.declaredClasses.filter { base.isAssignableFrom(it) }.toSet()

    @Test
    fun aPhotoUriCarriesItsGenerationIdCrcAndSize() {
        val uri = Wire.photo("net.seilent.funeplayer.library", 1L shl 32 or 4, PHOTO, 1080, 1920)
        assertEquals(1L shl 32 or 4, Wire.generation(uri))
        assertEquals(PhotoAsk(PHOTO.id, 0x5EC5, 1080, 1920), Wire.photoOf(uri))
        assertNull(Wire.artRef(uri))
        assertNull(Wire.photoOf(Wire.art("net.seilent.funeplayer.library", 4, ArtRef.Cover(1, "cover.jpg"), 300)))
    }

    @Test
    fun everyItemCrosses() = same(ITEMS, { writeItem(it) }, { readItem() })

    @Test
    fun anEqViewItsCallsAndAnswersRoundTrip() {
        same(EQ_CALLS, { writeCall(it) }, { readCall() })
        same(EQ_REPLIES, { writeReply(it) }, { readReply() })
        same(EQ_ITEMS, { writeItem(it) }, { readItem() })
    }

    @Test
    fun everyQueryCrosses() = same(QUERIES, { writeQuery(it) }, { readQuery() })

    @Test
    fun everyAnswerCrosses() {
        same(ANSWERS, { writeAnswer(it) }, { readAnswer() })
        val bytes = byteArrayOf(0, 5, 37, 1)
        val back = trip<Answer>(Answer.Bytes(bytes), { writeAnswer(it) }, { readAnswer() })
        assertArrayEquals(bytes, (back as Answer.Bytes).bytes)
    }

    @Test
    fun theParcelableWrappersCarryTheirValues() {
        for (c in CALLS) assertEquals(c, wrapped(CallP(c), CallP.CREATOR).value)
        for (r in REPLIES) assertEquals(r, wrapped(ReplyP(r), ReplyP.CREATOR).value)
        for (s in STATES) assertEquals(s, wrapped(StateP(s), StateP.CREATOR).value)
        for (e in EVENTS) assertEquals(e, wrapped(EventP(e), EventP.CREATOR).value)
        for (i in ITEMS) assertEquals(i, wrapped(ItemP(i), ItemP.CREATOR).value)
    }

    @Test
    fun marshalledBytesReadBack() {
        val q = Query.Rows(Listing.Search("night", Kind.Song), 20, 50)
        assertEquals(q, Wire.read(Wire.bytes { writeQuery(q) }) { readQuery() })
        val a = Answer.Paged(Page(4, 0, 2, ROWS.take(2), 3))
        assertEquals(a, Wire.read(Wire.bytes { writeAnswer(a) }) { readAnswer() })
    }

    @Test
    fun artUrisCarryTheRefSideAndGeneration() {
        val g = 3L shl 32 or 9
        for (ref in listOf(ArtRef.Embedded(12, 4096, 70_000), ArtRef.Cover(13, "folder.jpg"))) {
            val uri = Wire.art("a.b.library", g, ref, 240)
            assertEquals(ref, Wire.artRef(uri))
            assertEquals(240, Wire.side(uri))
            assertEquals(g, Wire.generation(uri))
        }
        assertEquals(g, Wire.generation(Wire.pages("a.b.library", g)))
        assertEquals(g, Wire.expiredOf(Wire.expiredMessage(g)))
        assertNull(Wire.expiredOf("not found"))
        assertNull(Wire.expiredOf(null))
    }

    @Test
    fun aTrackRefNeverCrosses() {
        val ref = ArtRef.Track(12, 3)
        assertTrue(runCatching { Wire.bytes { writeArtRef(ref) } }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { Wire.art("a.b.library", 1, ref, 240) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun aPhoneLyricsCallCrossesWithItsKeyAndDuration() {
        val c = Call.PhoneLyrics("夜に駆ける", "YOASOBI", 0)
        assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
    }

    @Test
    fun aLyricReplyCrossesWithItsTextAndSourceOrNone() {
        for (r in listOf(Reply.Lyric("[00:01.00]夜\n", "lrclib"), Reply.Lyric("plain words", "netease"), Reply.Lyric(null, null))) {
            assertEquals(r, trip<Reply>(r, { writeReply(it) }, { readReply() }))
        }
    }

    @Test
    fun theLyricsItemCarriesItsOnlineCountAndSources() {
        for (i in listOf(Item.LyricsState(true, 4, 1L shl 33), Item.LyricsState(false, 9, 2, listOf("netease" to true, "lrclib" to false)))) {
            assertEquals(i, trip<Item>(i, { writeItem(it) }, { readItem() }))
        }
    }

    @Test
    fun aLyricSourceCallCrossesWithItsIdAndFlag() {
        for (c in listOf(Call.LyricSource("netease", true), Call.LyricSource("lrclib", false))) {
            assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
        }
    }

    @Test
    fun aLyricMoveCallCrossesWithItsIdAndStep() {
        for (c in listOf(Call.LyricMove("netease", -1), Call.LyricMove("lrclib", 1))) {
            assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
        }
    }

    @Test
    fun anArtBlockCallRoundTrips() {
        for (c in listOf(Call.ArtBlock("fetch name:utada hikaru 5", 0x5EC5, false), Call.ArtBlock("fetch b539e453-c4fe-47e3-8a07-8517eac74429 9", -1, true))) {
            assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
        }
    }

    @Test
    fun anArtUnblockCallRoundTrips() {
        for (c in listOf(Call.ArtUnblock("name:宇多田ヒカル", 1L shl 40, false), Call.ArtUnblock("b539e453-c4fe-47e3-8a07-8517eac74429", 7, true))) {
            assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
        }
    }

    @Test
    fun anArtStateItemRoundTrips() {
        for (i in listOf(Item.ArtState(ArtView(3, 1, 1L shl 33)), Item.ArtState(ArtView(0, 0, 2, ART_SOURCES)))) {
            assertEquals(i, trip<Item>(i, { writeItem(it) }, { readItem() }))
        }
    }

    @Test
    fun anArtSourcesCallRoundTrips() {
        for (c in listOf(Call.ArtSources(listOf("deezer", "commons"), listOf("commons")), Call.ArtSources(emptyList(), emptyList()))) {
            assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
        }
    }

    @Test
    fun anArtKeyCallRoundTrips() {
        for (c in listOf(Call.ArtKey("0123abcd"), Call.ArtKey(""))) assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
    }

    @Test
    fun anArtClearCallRoundTrips() {
        for (c in listOf(Call.ArtClear("deezer"), Call.ArtClear(null))) assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
    }

    @Test
    fun aNumberReplyRoundTrips() {
        for (r in listOf(Reply.Number(0), Reply.Number(2001), Reply.Number(-1))) assertEquals(r, trip<Reply>(r, { writeReply(it) }, { readReply() }))
    }

    @Test
    fun anArtUsageQueryRoundTrips() {
        assertEquals(Query.ArtUsage, trip<Query>(Query.ArtUsage, { writeQuery(it) }, { readQuery() }))
    }

    @Test
    fun anArtUsageAnswerRoundTrips() {
        for (a in listOf(ART_USAGE, Answer.ArtUsage(ArtUse(0, 0), emptyMap()))) assertEquals(a, trip<Answer>(a, { writeAnswer(it) }, { readAnswer() }))
    }

    @Test
    fun anArtListsQueryRoundTrips() {
        assertEquals(Query.ArtLists, trip<Query>(Query.ArtLists, { writeQuery(it) }, { readQuery() }))
    }

    @Test
    fun anArtListsAnswerRoundTrips() {
        for (a in listOf(ART_LISTS, Answer.ArtLists(emptyList(), emptyList()))) {
            assertEquals(a, trip<Answer>(a, { writeAnswer(it) }, { readAnswer() }))
        }
    }

    @Test
    fun anArtBrowseCallRoundTrips() {
        for (c in listOf(Call.ArtBrowse("宇多田ヒカル", "b539e453-c4fe-47e3-8a07-8517eac74429", 130, "Utada"), Call.ArtBrowse("A", null, 65, ""))) {
            assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
        }
    }

    @Test
    fun anArtOfferCallRoundTrips() {
        for (c in ART_OFFERS) assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
    }

    @Test
    fun anArtStopCallRoundTrips() {
        for (c in listOf(Call.ArtStop(3), Call.ArtStop(1L shl 40), Call.ArtStop(Call.ArtStop.OFFER))) assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
    }

    @Test
    fun anArtPickCallRoundTrips() {
        for (c in ART_PICKS) assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
    }

    @Test
    fun anArtUndoPickCallRoundTrips() {
        for (c in listOf(Call.ArtUndoPick("name:a", 5), Call.ArtUndoPick("", 1L shl 40))) assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
    }

    @Test
    fun anArtTryAgainCallRoundTrips() {
        for (c in listOf(Call.ArtTryAgain("b539e453-c4fe-47e3-8a07-8517eac74429", 7), Call.ArtTryAgain("name:b", 0))) {
            assertEquals(c, trip<Call>(c, { writeCall(it) }, { readCall() }))
        }
    }

    @Test
    fun anOffersReplyRoundTrips() {
        for (r in OFFERS) assertEquals(r, trip<Reply>(r, { writeReply(it) }, { readReply() }))
    }

    @Test
    fun aBrowseStateItemRoundTrips() {
        for (i in listOf(Item.BrowseState(4, 9), Item.BrowseState(1L shl 40, 0))) assertEquals(i, trip<Item>(i, { writeItem(it) }, { readItem() }))
    }

    @Test
    fun aBrowseQueryRoundTrips() {
        for (q in listOf(Query.Browse(4, 0), Query.Browse(1L shl 40, 12))) assertEquals(q, trip<Query>(q, { writeQuery(it) }, { readQuery() }))
    }

    @Test
    fun aPickForQueryRoundTrips() {
        for (q in listOf(Query.PickFor(8, null), Query.PickFor(null, "Ado"), Query.PickFor(null, null))) {
            assertEquals(q, trip<Query>(q, { writeQuery(it) }, { readQuery() }))
        }
    }

    @Test
    fun aBrowseAnswerRoundTrips() {
        for (a in listOf(BROWSE, Answer.Browse(emptyList(), emptyList(), false))) assertEquals(a, trip<Answer>(a, { writeAnswer(it) }, { readAnswer() }))
    }

    @Test
    fun aPickForAnswerRoundTrips() {
        for (a in listOf(PICK_FOR, Answer.PickFor(emptyList(), emptyList()))) assertEquals(a, trip<Answer>(a, { writeAnswer(it) }, { readAnswer() }))
    }

    @Test
    fun aTileAndAnOfferUriCarryTheirIdAndIndex() {
        assertEquals(PickAsk(true, 1L shl 40, 3), Wire.pickOf(Wire.tile("net.seilent.funeplayer.library", 1L shl 40, 3)))
        assertEquals(PickAsk(false, 7, 0), Wire.pickOf(Wire.offer("net.seilent.funeplayer.library", 7, 0)))
        assertNull(Wire.pickOf(Wire.photo("net.seilent.funeplayer.library", 4, PHOTO, 1080, 1920)))
        assertNull(Wire.photoOf(Wire.tile("net.seilent.funeplayer.library", 7, 0)))
    }

    @Test
    fun aPhotoRefCarriesItsWrongPickedAndCardFlags() {
        for (r in listOf(PHOTO, PHOTO.copy(wrong = true), PHOTO.copy(picked = true), PHOTO.copy(card = true))) {
            assertEquals(Answer.Photo(r), trip<Answer>(Answer.Photo(r), { writeAnswer(it) }, { readAnswer() }))
        }
    }

    @Test
    fun aBusyTextCrossesInItsMessageForm() {
        assertEquals("index busy", Wire.busyOf(Wire.busyMessage("index busy")))
        assertEquals("", Wire.busyOf(Wire.busyMessage("")))
        assertNull(Wire.busyOf(Wire.expiredMessage(3)))
        assertNull(Wire.busyOf(null))
    }

    private companion object {
        val LISTINGS = listOf(
            Listing.Artists, Listing.Albums, Listing.Songs, Listing.Genres, Listing.Playlists,
            Listing.ArtistAlbums(3), Listing.ArtistTracks(4), Listing.AlbumTracks(5), Listing.GenreAlbums(6),
            Listing.GenreTracks(7), Listing.PlaylistTracks(8), Listing.Folder(), Listing.Folder(9), Listing.FolderTracks(10),
            Listing.Search("night"), Listing.Search("夜", Kind.Album), Listing.Favorites, Listing.Pins, Listing.History,
            Listing.NewAlbums, Listing.Queue,
        )
        val FORMAT = Format(192000, 24, 2)
        val EVENTS = listOf(
            EngineEvent.Started(1), EngineEvent.Ended(2), EngineEvent.Failed(3, "rate above the ceiling"), EngineEvent.OutputLost,
            EngineEvent.RouteTimeout, EngineEvent.FormatChanged(FORMAT, Format(96000, 24, 2)), EngineEvent.RouteChanged(Output.Usb, true),
            EngineEvent.Xruns(4), EngineEvent.QueueChanged, EngineEvent.Scan(ScanProgress(true, 30, false)),
        )
        val ROWS = listOf(
            Row(1, Kind.Song, "Room 1", "Cobalt Rooms", ArtRef.Embedded(1, 512, 9000), no = 1, durationMs = 214_000, year = 2003, album = "Cobalt Rooms"),
            Row(2, Kind.Album, "Paper Lanterns", "Mika", ArtRef.Cover(2, "cover.jpg"), year = 1997, count = 12),
            Row(3, Kind.Artist, "Mika", "", null, count = 3, count2 = 31),
            Row(4, Kind.Playlist, "playlist 1", "", null, count = 0, writable = true),
            Row(5, Kind.Folder, "Music", "", null),
        )
        val STATES = listOf(
            PlayerState(),
            PlayerState(
                queueSize = 13, queueRevision = 8, index = 2, track = 41, origin = Listing.AlbumTracks(5), playing = true,
                anchor = Anchor(88200, 44100, 123_456_789, true, 180_000), shuffle = true, repeat = Repeat.One, route = Output.BitPerfect,
                resampled = true, input = FORMAT, output = Format(96000, 24, 2), xruns = 3,
            ),
            PlayerState(queueSize = 2, index = 1, track = 7, playing = true, sleepAtNanos = 2_700_000_000_000L),
            PlayerState(queueSize = 3, index = 2, track = 9, playing = true, fails = PlayFails(4, 3, 2, 3, "Worn Groove", true)),
            PlayerState(queueSize = 1, index = 0, track = 9, noOutput = true),
        )
        val SOUNDS = listOf(
            Sound(true, 0, ReplayGain.Off, 0f, Crossfeed.Off, 100, Tube.Off, Output.System, null, null, null),
            Sound(false, 4000, ReplayGain.Album, -3.5f, Crossfeed.JanMeier, 150, Tube.High, Output.Usb, 195, 41, 5),
        )
        val TRACKS = listOf(
            TrackSet.Ids(listOf(5, 6)), TrackSet.Listed(Listing.AlbumTracks(4), 1L shl 32 or 3), TrackSet.Listed(Listing.GenreTracks(2), 4),
            TrackSet.Ids(emptyList()),
        )
        val EQ_FILTER = EqFilter(EqFilterType.LowShelf, 105_000, -15, 70)
        val EQ_STAGED = listOf<(Boolean) -> Call>(
            { c -> Call.EqOn(false, c) }, { c -> Call.EqPick("Room One", c) }, { c -> Call.EqPreamp(-40, c) },
            { c -> Call.EqFilterSet(1, EqPart.Q, 70, c) }, { c -> Call.EqAdd(EQ_FILTER, c) }, { c -> Call.EqRemove(c) }, { c -> Call.EqSave(c) },
            { c -> Call.EqReset(c) }, { c -> Call.EqImport("Room One ParametricEQ.txt", "Preamp: -3 dB", c) }, { c -> Call.EqUpdate("Room One", c) },
        )
        val EQ_CALLS = EQ_STAGED.map { it(false) } + EQ_STAGED.map { it(true) } +
            listOf(Call.EqDelete("Room One"), Call.EqExport("Room One"), Call.EqRename("Room One", "Hall"))
        val EQ_REPLIES = EqAnswer.entries.map { Reply.Eq(it, "Preset 1", emptyList()) } + Reply.Eq(EqAnswer.Refused, null, listOf("no valid filters")) +
            Reply.Eq(EqAnswer.Done, "Room One ParametricEQ.txt", emptyList(), "Preamp: -3.0 dB\n")
        val EQ_ROOM = EqView(
            false, "Room One", listOf("Preset 2", "Room One"), EqCurve(-30, listOf(EqFilter(EqFilterType.Peak, 1_000_000, 20, 141), EQ_FILTER)),
            false, EqLevels(1, 96_000, 0, false, 0, -12, -45, -9, true),
        )
        val EQ_ITEMS = listOf(
            Item.EqState(EqView(), EqView()),
            Item.EqState(EQ_ROOM, EQ_ROOM.copy(on = true, key = "custom", shown = EqCurve(-40, emptyList()), origin = "Room One")),
            Item.EqState(EqView(key = "Gone", missing = true, levels = EqLevels(dsd = 2, dop = true, dopTrim = 3)), EqView(key = "Room One")),
        )
        val PLAY_PREFS = PlayThrough.entries.map { PlayPrefs(it, null, ResumeMode.Off) } + listOf(
            PlayPrefs(PlayThrough.Playlist, Listing.PlaylistTracks(8), ResumeMode.Track), PlayPrefs(PlayThrough.Playlist, Listing.Favorites),
            PlayPrefs(PlayThrough.Albums, Listing.Favorites, ResumeMode.Position), PlayPrefs(),
        )
        val PLAY_CALLS = PLAY_PREFS.map { Call.SetPlay(it) }
        val ART_OFFERS = listOf(
            Call.ArtOffer(4, 2, null, null, "Ado"), Call.ArtOffer(0, -1, "17.jpg", null, "宇多田ヒカル"),
            Call.ArtOffer(0, -1, null, "https://musicbrainz.org/artist/b539e453-c4fe-47e3-8a07-8517eac74429", "Utada Hikaru"),
        )
        val ART_PICKS = listOf(
            Call.ArtPick(5, 0, PickWindow(120, 0, 450, 600), "Ado", null, true), Call.ArtPick(5, 1, null, "宇多田ヒカル", "b539e453-c4fe-47e3-8a07-8517eac74429", false),
        )
        val OFFERS = listOf(
            Reply.Offers(5, listOf(PickOffer("image", "commons", "File:A.jpg", 800, 600, PickWindow(175, 0, 450, 600), 210), PickOffer("artist", "musicbrainz", "Ado", 0, 0, null, null))),
            Reply.Offers(6, emptyList(), "image too small"), Reply.Offers(1L shl 40, emptyList()),
        )
        val BROWSE = Answer.Browse(
            listOf("commons", "youtube", "deezer"), listOf(TileRef("commons", "宇多田ヒカル 2010", 0), TileRef("deezer", "", 7)), true, mapOf("youtube" to "youtube search unavailable"),
        )
        val PICK_FOR = Answer.PickFor(listOf("宇多田ヒカル", "Ado"), listOf("b539e453-c4fe-47e3-8a07-8517eac74429", ""))
        val CALLS = listOf(
            Call.Play(listOf(1, 2, 3), 1, 500), Call.PlayListing(Listing.Songs, 1L shl 32 or 1, 3, 0), Call.PlayListing(Listing.AlbumTracks(4), 2, -1, 0, true), Call.Toggle, Call.Pause, Call.Resume,
            Call.Next, Call.Prev, Call.Seek(10_000), Call.Stop, Call.Enqueue(listOf(4)), Call.EnqueueListing(Listing.AlbumTracks(5), 2),
            Call.PlayNext(emptyList()), Call.PlayNextListing(Listing.Queue, 3), Call.Move(4, 0, 9), Call.Remove(1, 10), Call.Clear,
            Call.Shuffle(true), Call.SetRepeat(Repeat.All), Call.AddRoot("content://tree/a"), Call.RemoveRoot("content://tree/b"),
            Call.Rescan, Call.Rebuild, Call.Pin(Kind.Album, 6), Call.Unpin(Kind.Song, 7), Call.ToggleFavorite(8), Call.CreatePlaylist(TRACKS[0]),
            Call.CreatePlaylist(TRACKS[1]), Call.PlaylistAdd(9, TRACKS[2]), Call.PlaylistAdd(9, TRACKS[3]), Call.PlaylistRemove(9, 0, 11), Call.PlaylistMove(9, 0, 2, 12),
            Call.DeletePlaylist(9), Call.Update(SOUNDS[1]), Call.SetVolume(50), Call.SetVolumePercent(45), Call.StepVolume(-1),
            Call.SetOffset(10, -500), Call.ScrobbleOn(ScrobbleService.ListenBrainz, true), Call.LastFmStart, Call.LastFmFinish,
            Call.ListenBrainzToken("token"), Call.SignOut(ScrobbleService.LastFm), Call.LyricsFetch(true), Call.SetDop(true),
            Call.PlayAt(3, 7), Call.PlayNextAt(5, 9), Call.FavoritesAdd(TRACKS[0]), Call.FavoritesRemove(1, 13), Call.FavoritesMove(0, 2, 14),
            Call.ArtistPhoto(false), Call.Sleep(45), Call.Sleep(0), Call.Delete(Kind.Album, 6, 1L shl 32 or 2, 3), Call.Delete(Kind.Song, 7, 4, 1),
            Call.PlaylistRename(9, "Road Mix"), Call.PlaylistRename(-2, "夜"), Call.PhoneLyrics("Idol", "YOASOBI", 213_000),
            Call.LyricSource("netease", false), Call.LyricMove("lrclib", 1),
            Call.ArtBlock("fetch name:a 5", 9, false), Call.ArtUnblock("name:a", 5, true), Call.ArtSources(listOf("deezer"), listOf("deezer")),
            Call.ArtKey("k"), Call.ArtClear(null), Call.ArtClear("commons"), Call.ArtBrowse("A", null, 65, "A"), Call.ArtStop(4),
            Call.ArtUndoPick("name:a", 5), Call.ArtTryAgain("name:a", 6),
        ) + ART_OFFERS + ART_PICKS + EQ_CALLS + PLAY_CALLS
        val REPLIES = listOf(
            Reply.Done, Reply.Flag(true), Reply.Flag(false), Reply.Id(3), Reply.Expired(4), Reply.Stale(5), Reply.Failed(Fault.Argument, "kind"),
            Reply.Failed(Fault.State, "state"), Reply.Failed(Fault.Busy, "library loading"), Reply.Failed(Fault.Refused, ""),
            Reply.Failed(Fault.NoCard, "card not available"), Reply.Failed(Fault.NoSpace, "no space"),
            Reply.Text("https://www.last.fm/api/auth/"), Reply.Text(null),
            Reply.Deleted(DelAnswer.Done, 0), Reply.Deleted(DelAnswer.Partly, 2), Reply.Deleted(DelAnswer.NoWrite, 1), Reply.Deleted(DelAnswer.Running, 1),
            Reply.Lyric("[00:01.00]one", "lrclib"), Reply.Lyric(null, null), Reply.Number(3),
        ) + Renamed.entries.map { Reply.Renamed(it) } + EQ_REPLIES + OFFERS
        val ART_SOURCES = listOf(ArtSource("deezer", "deezer", true), ArtSource("fanarttv", "fanart.tv", true, false), ArtSource("commons", "commons", false, true))
        val ITEMS = listOf(
            Item.Generation(1L shl 32 or 2, true), Item.Generation(3, false),
            Item.Roots(listOf(Root(1, "content://tree/a", true))), Item.Roots(emptyList()),
            Item.ScanState(ScanProgress(false, 41, false)), Item.QuickplayRevision(3), Item.FavoritesRevision(4), Item.PlaylistsRevision(5),
            Item.SoundState(SOUNDS[0]),
            Item.ScrobbleState(ScrobbleView(true, "aster", false, "", 3, "sign in again", "", true, true)), Item.ScrobbleState(ScrobbleView()),
            Item.LyricsState(true, 7), Item.LyricsState(false, 2, 3), Item.LyricsState(true, 1, 0, listOf("lrclib" to true, "netease" to false)),
            Item.DacState(true, null), Item.DacState(false, true, "replug the dac"),
            Item.OutputsState(Outputs(listOf(Output.System, Output.Usb), "dac", true, true, "no permission", false)), Item.OutputsState(Outputs()),
            Item.PhotoState(true, 3), Item.PhotoState(false, 1L shl 40),
            Item.ArtState(ArtView()), Item.ArtState(ArtView(2, 0, 5, ART_SOURCES)), Item.BrowseState(4, 9),
        ) + EQ_ITEMS + PLAY_PREFS.map { Item.PlayState(it) }
        val QUERIES = listOf(
            Query.Rows(Listing.Songs, 0, 500), Query.Sections(Listing.Artists), Query.Jump(Listing.Albums, 37, 20),
            Query.IndexOf(Listing.Pins, Kind.Artist, 4), Query.Info(1), Query.Ids(2), Query.Pinned(Kind.Song, 3), Query.ArtOf(4),
            Query.Favorite(5), Query.Offset(6), Query.LyricText(7), Query.Photo(8), Query.PhotoOf("Utada Hikaru"), Query.Credits(500, 500),
            Query.DeleteOffer(9), Query.ArtLists, Query.ArtUsage, Query.Browse(4, 2), Query.PickFor(8, null), Query.PickFor(null, "Ado"),
            Query.Deleting(Kind.Album, 9), Query.Deleting(Kind.Song, -3),
        )
        val PHOTO = PhotoRef("card r2 source 0123456789abcdef 700 1700000000 420 310", 0x5EC5, "宇多田ヒカル", "commons", "Jane Doe", "")
        val ART_USAGE = Answer.ArtUsage(ArtUse(3, 1L shl 33), mapOf("commons" to ArtUse(2, 700_000), "deezer" to ArtUse(1, (1L shl 33) - 700_000)))
        val ART_LISTS = Answer.ArtLists(
            listOf(ArtRow("宇多田ヒカル", "commons", "b539e453-c4fe-47e3-8a07-8517eac74429", 5, "block"), ArtRow("Ado", "wrong artist", "name:ado", 1L shl 40, "reject")),
            listOf(ArtRow("Mika", "gallery", "name:mika", 7, "image"), ArtRow("B", "no image", "name:b", 8, "none")),
        )
        val ANSWERS = listOf(
            Answer.Paged(Page(2, 0, 1, ROWS.take(1), 0)), Answer.Paged(null), Answer.Index(3), Answer.Index(null),
            Answer.Info(TrackInfo("p", listOf("l"))), Answer.Info(null), Answer.Ids(TrackIds(listOf(1), 2, 3, listOf(4))), Answer.Ids(null),
            Answer.Flag(true), Answer.Art(ArtRef.Cover(1, "cover.jpg")), Answer.Art(null), Answer.Number(-250), Answer.Text("lyrics"),
            Answer.Text(null), Answer.Photo(PHOTO), Answer.Photo(PHOTO.copy(crc = 0, name = "", source = "", credit = "", page = "https://x")),
            Answer.Photo(null), Answer.Credits(0, 0, emptyList()),
            Answer.Credits(500, 2001, listOf(PhotoCredit("宇多田ヒカル", "commons", "Jane Doe", "CC BY 4.0", "https://commons.wikimedia.org/wiki/File:A.jpg"), PhotoCredit("B", "", "", "", ""))),
            Answer.Offer(DeleteOffer(3, -5)), Answer.Offer(DeleteOffer(1, null)), Answer.Offer(null),
            Answer.Photo(PHOTO.copy(wrong = true, picked = true)), ART_LISTS, ART_USAGE, BROWSE, PICK_FOR,
        )
    }
}
