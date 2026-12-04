package net.seilent.funeplayer.client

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
import net.seilent.funeplayer.engine.CardCredit
import net.seilent.funeplayer.engine.CardCredits
import net.seilent.funeplayer.engine.CardPhoto
import net.seilent.funeplayer.engine.CardTier
import net.seilent.funeplayer.engine.DacAnswer
import net.seilent.funeplayer.engine.JniCodec
import net.seilent.funeplayer.engine.JniCodec.answer
import net.seilent.funeplayer.engine.JniCodec.call
import net.seilent.funeplayer.engine.JniCodec.event
import net.seilent.funeplayer.engine.JniCodec.item
import net.seilent.funeplayer.engine.JniCodec.listing
import net.seilent.funeplayer.engine.JniCodec.native
import net.seilent.funeplayer.engine.JniCodec.photoArtists
import net.seilent.funeplayer.engine.JniCodec.photoCredits
import net.seilent.funeplayer.engine.JniCodec.query
import net.seilent.funeplayer.engine.JniCodec.reply
import net.seilent.funeplayer.engine.JniCodec.routeAnswer
import net.seilent.funeplayer.engine.JniCodec.state
import net.seilent.funeplayer.engine.NativeEvent
import net.seilent.funeplayer.engine.PhotoArtist
import net.seilent.funeplayer.engine.PhotoArtists
import net.seilent.funeplayer.engine.PhotoStore
import net.seilent.funeplayer.engine.RouteAnswer
import net.seilent.funeplayer.engine.RouteEnc
import net.seilent.funeplayer.engine.RouteFmt
import net.seilent.funeplayer.engine.SafErr
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.ArtSource
import net.seilent.funeplayer.wire.ArtUse
import net.seilent.funeplayer.wire.ArtView
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.DelAnswer
import net.seilent.funeplayer.wire.DeleteOffer
import net.seilent.funeplayer.wire.Fault
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.PickOffer
import net.seilent.funeplayer.wire.PickWindow
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Reply
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JniCodecTest {
    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and BYTE) }

    private fun bytes(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(HEX).toByte() }

    private fun <T> same(values: List<T>, write: JniCodec.Out.(T) -> Unit, read: JniCodec.In.() -> T) {
        for (v in values) assertEquals(v, JniCodec.decode(JniCodec.encode { write(v) }, read))
    }

    @Test
    fun callsMatchTheNativeGoldenBytes() {
        assertEquals("070000008813000000000000", hex(JniCodec.callBytes(Call.Seek(5000))))
        assertEquals(
            "010000000d0000000200000061620100000001000000030000000000000002000000e80300000000000000000000",
            hex(JniCodec.callBytes(Call.PlayListing(Listing.Search("ab", Kind.Album), 3, 2, 1000))),
        )
        assertEquals(
            "010000000d0000000200000061620100000001000000030000000000000002000000e80300000000000001000000",
            hex(JniCodec.callBytes(Call.PlayListing(Listing.Search("ab", Kind.Album), 3, 2, 1000, true))),
        )
        assertEquals("2a000000030000000700000000000000", hex(JniCodec.callBytes(Call.PlayAt(3, 7))))
        assertEquals("2b000000050000000900000000000000", hex(JniCodec.callBytes(Call.PlayNextAt(5, 9))))
        assertEquals("2f0000000100000000000000", hex(JniCodec.callBytes(Call.EqOn(true))))
        assertEquals("2f0000000000000001000000", hex(JniCodec.callBytes(Call.EqOn(false, true))))
        assertEquals("3000000008000000526f6f6d204f6e6500000000", hex(JniCodec.callBytes(Call.EqPick("Room One"))))
        assertEquals("31000000d8ffffff00000000", hex(JniCodec.callBytes(Call.EqPreamp(-40))))
        assertEquals("3200000001000000030000004600000000000000", hex(JniCodec.callBytes(Call.EqFilterSet(1, EqPart.Q, 70))))
        assertEquals("3300000002000000289a0100f1ffffff4600000000000000", hex(JniCodec.callBytes(Call.EqAdd(EqFilter(EqFilterType.LowShelf, 105_000, -15, 70)))))
        assertEquals("3400000000000000", hex(JniCodec.callBytes(Call.EqRemove())))
        assertEquals("3500000001000000", hex(JniCodec.callBytes(Call.EqSave(true))))
        assertEquals("3600000000000000", hex(JniCodec.callBytes(Call.EqReset())))
        assertEquals("3700000008000000526f6f6d204f6e65", hex(JniCodec.callBytes(Call.EqDelete("Room One"))))
        assertEquals(
            "3800000008000000526f6f6d204f6e650d000000507265616d703a202d3320644200000000",
            hex(JniCodec.callBytes(Call.EqImport("Room One", "Preamp: -3 dB"))),
        )
        assertEquals("3e00000008000000526f6f6d204f6e6501000000", hex(JniCodec.callBytes(Call.EqUpdate("Room One", true))))
        assertEquals("3f00000008000000526f6f6d204f6e65", hex(JniCodec.callBytes(Call.EqExport("Room One"))))
        assertEquals("2900000001000000", hex(JniCodec.callBytes(Call.SetDop(true))))
        assertEquals(
            "3b00000003000000010000000a000000080000000000000001000000",
            hex(JniCodec.callBytes(Call.SetPlay(PlayPrefs(PlayThrough.Playlist, Listing.PlaylistTracks(8), ResumeMode.Track)))),
        )
        assertEquals("3b000000010000000000000000000000", hex(JniCodec.callBytes(Call.SetPlay(PlayPrefs(PlayThrough.Folders, null, ResumeMode.Off)))))
        assertEquals("2900000000000000", hex(JniCodec.callBytes(Call.SetDop(false))))
        assertEquals("18000000000000000200000005000000000000000600000000000000", hex(JniCodec.callBytes(Call.CreatePlaylist(TrackSet.Ids(listOf(5, 6))))))
        assertEquals(
            "190000000900000000000000010000000700000004000000000000000300000000000000",
            hex(JniCodec.callBytes(Call.PlaylistAdd(9, TrackSet.Listed(Listing.AlbumTracks(4), 3)))),
        )
        assertEquals("2c00000000000000010000000800000000000000", hex(JniCodec.callBytes(Call.FavoritesAdd(TrackSet.Ids(listOf(8))))))
        assertEquals("2d000000010000000d00000000000000", hex(JniCodec.callBytes(Call.FavoritesRemove(1, 13))))
        assertEquals("2e00000000000000020000000e00000000000000", hex(JniCodec.callBytes(Call.FavoritesMove(0, 2, 14))))
        assertEquals("030000000f00000000000000feffffffffffffff", hex(JniCodec.queryBytes(Query.IndexOf(Listing.Pins, Kind.Artist, -2))))
        assertEquals("0e0000000700000000000000", hex(JniCodec.queryBytes(Query.DeleteOffer(7))))
        assertEquals("13000000010000000700000000000000", hex(JniCodec.queryBytes(Query.Deleting(Kind.Album, 7))))
    }

    @Test
    fun stateItemsPagesAndUpdateMatchTheNativeGoldenBytes() {
        val state = PlayerState(
            queueSize = 3, queueRevision = 7, index = 1, track = 42, origin = Listing.AlbumTracks(5), playing = true,
            anchor = Anchor(44100, 44100, 1_000_000, true, 180_000), repeat = Repeat.All, route = Output.Usb,
            input = Format(44100, 16, 2), xruns = 2, fails = PlayFails(2, 2, 1, 2, "ab", true), noOutput = true,
        )
        assertEquals(state, JniCodec.stateOf(bytes("03000000070000000000000001000000010000002a00000000000000010000000700000005000000000000000100000044ac00000000000044ac000040420f00000000000100000020bf020000000000000000000100000002000000000000000100000044ac00001000000002000000000000000200000000000000020000000200000001000000020000000200000061620100000001000000")))
        val row = Row(11, Kind.Song, "a", "b", null, no = 1, durationMs = 2000)
        assertEquals(Answer.Paged(Page(9, 0, 1, listOf(row), 4)), JniCodec.answerOf(bytes("000000000100000009000000000000000000000001000000010000000b00000000000000020000000100000061010000006200000000010000000100000001000000d00700000000000000000000ffffffff0000000000000000000000000400000000000000")))
        val sound = Sound(false, 500, ReplayGain.Album, -1.5f, Crossfeed.ChuMoy, 80, Tube.Mid, Output.Usb, 195, null, 5)
        val items = listOf(
            Item.Generation(3, true), Item.Roots(listOf(Root(0, "u", true))), Item.ScanState(ScanProgress(true, 5, false, 7)),
            Item.QuickplayRevision(1), Item.FavoritesRevision(2), Item.PlaylistsRevision(3), Item.SoundState(sound),
            Item.EqState(EqView(), EqView()),
        )
        assertEquals(items, JniCodec.itemsOf(bytes("080000000000000003000000000000000100000001000000010000000000000000000000010000007501000000020000000100000005000000000000000700000000000000000000000000000000000000010000000300000001000000000000000400000002000000000000000500000003000000000000000600000000000000f4010000020000000000c0bf0200000050000000020000000200000001000000c30000000000000001000000050000000c00000001000000030000006f6666000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000ffffffff01000000030000006f66660000000000000000000000000000000000000000000000000000000000000000000000000000000000000000ffffffff")))
        assertEquals("1d00000000000000f4010000020000000000c0bf0200000050000000020000000200000001000000c3000000000000000100000005000000", hex(JniCodec.callBytes(Call.Update(sound))))
    }

    @Test
    fun deletesMatchTheNativeGoldenBytes() {
        assertEquals("3c000000010000000600000000000000030000000000000002000000", hex(JniCodec.callBytes(Call.Delete(Kind.Album, 6, 3, 2))))
        assertEquals(NativeEvent.Done(7, Reply.Deleted(DelAnswer.Partly, 2)), JniCodec.nativeOf(bytes("030000000700000000000000080000000100000002000000")))
        assertEquals(NativeEvent.Done(8, Reply.Deleted(DelAnswer.NoWrite, 1)), JniCodec.nativeOf(bytes("030000000800000000000000080000000600000001000000")))
    }

    @Test
    fun aRebuildAndTheScanCountsMatchTheNativeGoldenBytes() {
        assertEquals("3d000000", hex(JniCodec.callBytes(Call.Rebuild)))
        assertEquals(
            listOf(Item.ScanState(ScanProgress(false, 9, false, 0, 4, 3, false))),
            JniCodec.itemsOf(bytes("0100000002000000000000000900000000000000000000000400000000000000030000000000000000000000")),
        )
    }

    @Test
    fun renamesMatchTheNativeGoldenBytes() {
        assertEquals("4000000008000000526f6f6d204f6e650400000048616c6c", hex(JniCodec.callBytes(Call.EqRename("Room One", "Hall"))))
        assertEquals("41000000070000000000000008000000526f6164204d6978", hex(JniCodec.callBytes(Call.PlaylistRename(7, "Road Mix"))))
        assertEquals(NativeEvent.Done(5, Reply.Renamed(Renamed.Done)), JniCodec.nativeOf(bytes("0300000005000000000000000900000000000000")))
        assertEquals(NativeEvent.Done(6, Reply.Renamed(Renamed.NameTaken)), JniCodec.nativeOf(bytes("0300000006000000000000000900000001000000")))
        assertEquals(NativeEvent.Done(7, Reply.Renamed(Renamed.NameNotAllowed)), JniCodec.nativeOf(bytes("0300000007000000000000000900000002000000")))
        assertEquals(NativeEvent.Done(8, Reply.Renamed(Renamed.Gone)), JniCodec.nativeOf(bytes("0300000008000000000000000900000003000000")))
        assertEquals(NativeEvent.Done(9, Reply.Eq(EqAnswer.Taken, null, emptyList())), JniCodec.nativeOf(bytes("0300000009000000000000000600000005000000ffffffff00000000ffffffff")))
    }

    @Test
    fun renamedKeepsTheNativeOrder() {
        assertEquals(listOf("Done", "NameTaken", "NameNotAllowed", "Gone"), Renamed.entries.map { it.name })
        assertEquals(listOf("Done", "Refused", "NoSpace", "Failed", "Fitting", "Taken"), EqAnswer.entries.map { it.name })
    }

    @Test
    fun delAnswerKeepsTheNativeOrder() {
        assertEquals(listOf("Done", "Partly", "Refused", "ReadOnly", "Cue", "NoCard", "NoWrite", "Running"), DelAnswer.entries.map { it.name })
    }

    @Test
    fun nativeGoldenBytesDecode() {
        assertEquals(NativeEvent.Done(9, Reply.Failed(Fault.State, "x")), JniCodec.nativeOf(bytes("03000000090000000000000005000000010000000100000078")))
        assertEquals(
            NativeEvent.Done(10, Reply.Failed(Fault.Busy, "library loading")),
            JniCodec.nativeOf(bytes("030000000a0000000000000005000000020000000f0000006c696272617279206c6f6164696e67")),
        )
        assertEquals(NativeEvent.Done(11, Reply.Failed(Fault.Refused, "")), JniCodec.nativeOf(bytes("030000000b00000000000000050000000300000000000000")))
        assertEquals(
            NativeEvent.Done(12, Reply.Failed(Fault.NoCard, "card not available")),
            JniCodec.nativeOf(bytes("030000000c0000000000000005000000040000001200000063617264206e6f7420617661696c61626c65")),
        )
        assertEquals(NativeEvent.Done(13, Reply.Failed(Fault.NoSpace, "no space")), JniCodec.nativeOf(bytes("030000000d000000000000000500000005000000080000006e6f207370616365")))
        assertEquals(NativeEvent.Done(14, Reply.Failed(Fault.Internal, "threw")), JniCodec.nativeOf(bytes("030000000e000000000000000500000006000000050000007468726577")))
        assertEquals(NativeEvent.Event(EngineEvent.RouteChanged(Output.BitPerfect, true)), JniCodec.nativeOf(bytes("0100000000000000060000000100000001000000")))
        assertEquals(NativeEvent.Event(EngineEvent.RouteChanged(Output.BitPerfect, true), 3), JniCodec.nativeOf(bytes("0100000003000000060000000100000001000000")))
        assertEquals(Answer.Index(5), JniCodec.answerOf(bytes("020000000100000005000000")))
        assertEquals(Answer.Index(null), JniCodec.answerOf(bytes("0200000000000000")))
        assertEquals(Answer.Offer(null), JniCodec.answerOf(bytes("0b00000000000000")))
        assertEquals(Answer.Offer(DeleteOffer(3, -5)), JniCodec.answerOf(bytes("0b000000010000000300000001000000fbffffffffffffff")))
        assertEquals(Answer.Offer(DeleteOffer(3, null)), JniCodec.answerOf(bytes("0b000000010000000300000000000000")))
        assertEquals(Reply.Eq(EqAnswer.Done, "Preset 1", emptyList()), JniCodec.decode(bytes("060000000000000008000000507265736574203100000000ffffffff")) { reply() })
        assertEquals(
            Reply.Eq(EqAnswer.Refused, null, listOf("no valid filters")),
            JniCodec.decode(bytes("0600000001000000ffffffff01000000100000006e6f2076616c69642066696c74657273ffffffff")) { reply() },
        )
        assertEquals(Reply.Eq(EqAnswer.Fitting, null, emptyList()), JniCodec.decode(bytes("0600000004000000ffffffff00000000ffffffff")) { reply() })
        assertEquals(
            Reply.Eq(EqAnswer.Done, "Room One ParametricEQ.txt", emptyList(), "Preamp: -3.0 dB\n"),
            JniCodec.decode(bytes("060000000000000019000000526f6f6d204f6e6520506172616d657472696345512e7478740000000010000000507265616d703a202d332e302064420a")) { reply() },
        )
        val room = EqView(false, "Room One", listOf("Preset 2", "Room One"), EqCurve(-30, listOf(EqFilter(EqFilterType.Peak, 1_000_000, 20, 141))), false, EqLevels(1, 96_000, 0, false, 0, -12, -45, -9, true))
        assertEquals(
            listOf(Item.EqState(room, room.copy(on = true, key = "custom", shown = EqCurve(-40, listOf(EqFilter(EqFilterType.Peak, 1_000_000, 20, 141))), origin = "Room One"))),
            JniCodec.itemsOf(bytes("010000000c0000000000000008000000526f6f6d204f6e650200000008000000507265736574203208000000526f6f6d204f6e6501000000e2ffffff010000000100000040420f00140000008d00000000000000010000000077010000000000000000000000000001000000f4ffffff01000000d3ffffff01000000f7ffffff01000000ffffffff0100000006000000637573746f6d01000000d8ffffff010000000100000040420f00140000008d00000000000000010000000077010000000000000000000000000001000000f4ffffff01000000d3ffffff01000000f7ffffff0100000008000000526f6f6d204f6e65")),
        )
        assertEquals(
            listOf(Item.EqState(EqView(key = "Gone", missing = true, levels = EqLevels(dsd = 2, dop = true, dopTrim = 3)), EqView())),
            JniCodec.itemsOf(bytes("010000000c0000000100000004000000476f6e65000000000000000001000000000000000000000002000000010000000300000000000000000000000000000000000000ffffffff01000000030000006f66660000000000000000000000000000000000000000000000000000000000000000000000000000000000000000ffffffff")),
        )
        assertEquals(listOf(Item.Generation(2, false)), JniCodec.itemsOf(bytes("0100000000000000020000000000000000000000")))
        assertEquals(listOf(Item.Generation(2, true)), JniCodec.itemsOf(bytes("0100000000000000020000000000000001000000")))
        assertEquals(listOf(Item.DacState(false, true)), JniCodec.itemsOf(bytes("010000000a000000000000000100000001000000ffffffff")))
        assertEquals(listOf(Item.DacState(true, null)), JniCodec.itemsOf(bytes("010000000a0000000100000000000000ffffffff")))
        assertEquals(
            listOf(Item.PlayState(PlayPrefs(PlayThrough.Playlist, Listing.Favorites, ResumeMode.Track))),
            JniCodec.itemsOf(bytes("010000000e00000003000000010000000e00000001000000")),
        )
        assertEquals(listOf(Item.PlayState(PlayPrefs())), JniCodec.itemsOf(bytes("010000000e000000000000000000000002000000")))
        assertEquals(
            listOf(Item.DacState(false, null, "replug the dac")),
            JniCodec.itemsOf(bytes("010000000a00000000000000000000000e0000007265706c75672074686520646163")),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun leftoverBytesAreRefused() {
        JniCodec.answerOf(bytes("020000000000000000"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun aTrackRefIsRefused() {
        JniCodec.encode { answer(Answer.Art(ArtRef.Track(12, 3))) }
    }

    @Test
    fun photoQueriesAndAnswersNeverReachTheNativeCore() {
        for (q in listOf(Query.Photo(1), Query.PhotoOf("A"), Query.Credits(0, 10), Query.ArtLists, Query.ArtUsage, Query.Browse(1, 0), Query.PickFor(2, null))) {
            assertTrue(runCatching { JniCodec.queryBytes(q) }.exceptionOrNull() is IllegalArgumentException)
        }
        for (a in listOf(Answer.Photo(null), Answer.Credits(0, 0, emptyList()), Answer.ArtLists(emptyList(), emptyList()), Answer.ArtUsage(ArtUse(0, 0), emptyMap()), Answer.Browse(emptyList(), emptyList(), true), Answer.PickFor(emptyList(), emptyList()))) {
            assertTrue(runCatching { JniCodec.encode { answer(a) } }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test
    fun everyCallListingAndQueryCrosses() {
        same(CALLS, { call(it) }, { call() })
        same(LISTINGS, { listing(it) }, { listing() })
        same(QUERIES, { query(it) }, { query() })
    }

    @Test
    fun everyNativeOutputCrosses() {
        same(EVENTS, { event(it) }, { event() })
        same(REPLIES, { reply(it) }, { reply() })
        same(ITEMS, { item(it) }, { item() })
        same(STATES, { state(it) }, { state() })
        same(ANSWERS, { answer(it) }, { answer() })
        val out = listOf(NativeEvent.State(STATES[1]), NativeEvent.Event(EVENTS[2]), NativeEvent.Event(EVENTS[3], 4), NativeEvent.Change(ITEMS[1]), NativeEvent.Done(7, Reply.Id(3)))
        same(out, { native(it) }, { native() })
        val raw = byteArrayOf(0, 5, 37, 1)
        val back = JniCodec.decode(JniCodec.encode { answer(Answer.Bytes(raw)) }) { answer() }
        assertArrayEquals(raw, (back as Answer.Bytes).bytes)
        assertEquals(ITEMS, JniCodec.itemsOf(JniCodec.encode { int(ITEMS.size); for (i in ITEMS) item(i) }))
    }

    @Test
    fun everySealedKindHasACase() {
        assertEquals(kinds(Call::class.java), CALLS.map { it.javaClass }.toSet())
        assertEquals(kinds(Item::class.java), ITEMS.map { it.javaClass }.toSet())
        assertEquals(kinds(Reply::class.java), REPLIES.map { it.javaClass }.toSet())
        assertEquals(kinds(Query::class.java) - FEATURE_QUERIES, QUERIES.map { it.javaClass }.toSet())
        assertEquals(kinds(Answer::class.java) - Answer.Bytes::class.java - FEATURE_ANSWERS, ANSWERS.map { it.javaClass }.toSet())
        assertEquals(kinds(EngineEvent::class.java), EVENTS.map { it.javaClass }.toSet())
        assertEquals(kinds(Listing::class.java), LISTINGS.map { it.javaClass }.toSet())
        assertEquals(kinds(NativeEvent::class.java), setOf(NativeEvent.State::class.java, NativeEvent.Event::class.java, NativeEvent.Change::class.java, NativeEvent.Done::class.java))
    }

    @Test
    fun dacAnswersMatchTheNativeGoldenBytes() {
        val probe = DacAnswer("", "/d", 0x1234, 0x5678, "S", -1, byteArrayOf(1, 2, 3))
        assertEquals("00000000020000002f6434120000785600000100000053ffffffff0300000001020300000000", hex(JniCodec.dacBytes(probe)))
        val hold = DacAnswer("", "/d", 0x1234, 0x5678, "", 7, byteArrayOf(9), intArrayOf(0, 1))
        assertEquals(
            "00000000020000002f64341200007856000000000000070000000100000009020000000000000001000000",
            hex(JniCodec.dacBytes(hold)),
        )
        assertEquals(
            "0d0000006e6f207065726d697373696f6e020000002f64000000000000000000000000ffffffff0000000000000000",
            hex(JniCodec.dacBytes(DacAnswer("no permission", "/d"))),
        )
    }

    @Test
    fun routeAnswersMatchTheNativeGoldenBytes() {
        val packed = RouteAnswer(true, RouteEnc.I24Packed, 7, RouteFmt(RouteEnc.I24Packed, 96000, 2))
        assertEquals("010000000200000007000000020000000077010002000000", hex(JniCodec.routeBytes(packed)))
        assertEquals(packed, JniCodec.routeOf(bytes("010000000200000007000000020000000077010002000000")))
        assertEquals("0100000000000000ffffffff000000000000000000000000", hex(JniCodec.routeBytes(RouteAnswer.MIXER)))
        val wide = RouteAnswer(true, RouteEnc.I32, 12, RouteFmt(RouteEnc.I32, 48000, 2))
        assertEquals("01000000030000000c0000000300000080bb000002000000", hex(JniCodec.routeBytes(wide)))
        same(listOf(packed, RouteAnswer.MIXER, wide), { routeAnswer(it) }, { routeAnswer() })
        assertEquals(listOf("None", "I16", "I24Packed", "I32"), RouteEnc.entries.map { it.name })
    }

    @Test
    fun photoArtistsMatchTheNativeGoldenBytes() {
        val card = CardPhoto(1, CardTier.Source, 700, 1_700_000_000, 0x5EC5, 420, 310, "A", "commons", "X")
        val p = PhotoArtists(
            listOf(PhotoArtist("A", "m1", 0x0102030405060708, card, ""), PhotoArtist("B", "", 9, null, "no sidecar")),
            listOf(PhotoStore(1, "found")),
        )
        assertEquals(
            p,
            JniCodec.photoArtistsOf(
                bytes(
                    "020000000100000041020000006d31080706050403020101000000010000000000000001000000bc0200000000000000f15365" +
                        "00000000c55e000000000000a401000036010000010000004107000000636f6d6d6f6e730100000058000000000100000042" +
                        "000000000900000000000000000000000a0000006e6f207369646563617201000000010000000000000005000000666f756e" +
                        "64",
                ),
            ),
        )
        same(listOf(p, PhotoArtists(emptyList(), emptyList())), { photoArtists(it) }, { photoArtists() })
        assertEquals(listOf("Artist", "Source"), CardTier.entries.map { it.name })
    }

    @Test
    fun photoCreditsMatchTheNativeGoldenBytes() {
        val p = CardCredits(listOf(CardCredit("A", "commons", "X")), listOf(PhotoStore(1, "artist index: none")))
        assertEquals(
            p,
            JniCodec.photoCreditsOf(
                bytes(
                    "01000000010000004107000000636f6d6d6f6e7301000000580100000001000000000000001200000061727469" +
                        "737420696e6465783a206e6f6e65",
                ),
            ),
        )
        same(listOf(p, CardCredits(emptyList(), emptyList())), { photoCredits(it) }, { photoCredits() })
    }

    @Test
    fun safErrKeepsTheNativeOrder() {
        assertEquals(listOf("Ok", "Gone", "Revoked", "Unmounted", "Io", "Timeout"), SafErr.entries.map { it.name })
    }

    private fun kinds(base: Class<*>): Set<Class<*>> = base.declaredClasses.filter { base.isAssignableFrom(it) }.toSet()

    private companion object {
        const val BYTE = 0xff
        val FEATURE_QUERIES = setOf(Query.Photo::class.java, Query.PhotoOf::class.java, Query.Credits::class.java, Query.ArtLists::class.java, Query.ArtUsage::class.java, Query.Browse::class.java, Query.PickFor::class.java)
        val FEATURE_ANSWERS = setOf(Answer.Photo::class.java, Answer.Credits::class.java, Answer.ArtLists::class.java, Answer.ArtUsage::class.java, Answer.Browse::class.java, Answer.PickFor::class.java)
        const val HEX = 16
        val LISTINGS = listOf(
            Listing.Artists, Listing.Albums, Listing.Songs, Listing.Genres, Listing.Playlists,
            Listing.ArtistAlbums(3), Listing.ArtistTracks(4), Listing.AlbumTracks(5), Listing.GenreAlbums(6),
            Listing.GenreTracks(7), Listing.PlaylistTracks(8), Listing.Folder(), Listing.Folder(-9), Listing.FolderTracks(10),
            Listing.Search("night"), Listing.Search("夜", Kind.Album), Listing.Favorites, Listing.Pins, Listing.History,
            Listing.NewAlbums, Listing.Queue,
        )
        val FORMAT = Format(192000, 24, 2)
        val EVENTS = listOf(
            EngineEvent.Started(1), EngineEvent.Ended(-2), EngineEvent.Failed(3, "rate above the ceiling"), EngineEvent.OutputLost,
            EngineEvent.RouteTimeout, EngineEvent.FormatChanged(FORMAT, Format(96000, 24, 2)), EngineEvent.RouteChanged(Output.Usb, true),
            EngineEvent.Xruns(4), EngineEvent.QueueChanged, EngineEvent.Scan(ScanProgress(true, 30, false, 1)),
            EngineEvent.Scan(ScanProgress(false, 30, true, 0, 5, 5, false)),
        )
        val ROWS = listOf(
            Row(Long.MIN_VALUE, Kind.Song, "Room 1", "Cobalt Rooms", ArtRef.Embedded(1, 512, 9000), no = 1, durationMs = 214_000, year = 2003, album = "Cobalt Rooms"),
            Row(2, Kind.Album, "Paper Lanterns", "Mika", ArtRef.Cover(2, "../cover.jpg"), year = 1997, count = 12),
            Row(3, Kind.Artist, "Mika", "", null, count = 3, count2 = 31),
            Row(4, Kind.Playlist, "playlist 1", "", null, count = 0, writable = true),
            Row(5, Kind.Folder, "Music", "", null),
        )
        val STATES = listOf(
            PlayerState(),
            PlayerState(
                queueSize = 13, queueRevision = 8, index = 2, track = Long.MAX_VALUE, origin = Listing.AlbumTracks(5), playing = true,
                anchor = Anchor(88200, 44100, 123_456_789, true, 180_000), shuffle = true, repeat = Repeat.One, route = Output.BitPerfect,
                resampled = true, input = FORMAT, output = Format(96000, 24, 2), xruns = 3,
            ),
        )
        val SOUNDS = listOf(
            Sound(true, 0, ReplayGain.Off, 0f, Crossfeed.Off, 100, Tube.Off, Output.System, null, null, null),
            Sound(false, 4000, ReplayGain.Album, -3.5f, Crossfeed.JanMeier, 150, Tube.High, Output.Usb, 195, 41, 5),
        )
        val CALLS = listOf(
            Call.Play(listOf(1, -2, 3), 1, 500), Call.PlayListing(Listing.Songs, 1, 3, 0), Call.Toggle, Call.Pause, Call.Resume,
            Call.Next, Call.Prev, Call.Seek(10_000), Call.Stop, Call.Enqueue(listOf(4)), Call.EnqueueListing(Listing.AlbumTracks(5), 2),
            Call.PlayNext(emptyList()), Call.PlayNextListing(Listing.Queue, 3), Call.Move(4, 0, 9), Call.Remove(1, 10), Call.Clear,
            Call.Shuffle(true), Call.SetRepeat(Repeat.All), Call.AddRoot("content://tree/a"), Call.RemoveRoot("content://tree/b"),
            Call.Rescan, Call.Rebuild, Call.Pin(Kind.Album, 6), Call.Unpin(Kind.Song, 7), Call.ToggleFavorite(8),
            Call.CreatePlaylist(TrackSet.Ids(listOf(5, 6))), Call.CreatePlaylist(TrackSet.Listed(Listing.AlbumTracks(4), 3)),
            Call.PlaylistAdd(9, TrackSet.Listed(Listing.GenreTracks(2), 4)), Call.PlaylistAdd(9, TrackSet.Ids(emptyList())), Call.PlaylistRemove(9, 0, 11), Call.PlaylistMove(9, 0, 2, 12),
            Call.DeletePlaylist(9), Call.Update(SOUNDS[1]), Call.SetVolume(50), Call.SetVolumePercent(45), Call.StepVolume(-1),
            Call.SetOffset(10, -500), Call.ScrobbleOn(ScrobbleService.LastFm, false),
            Call.LastFmStart, Call.LastFmFinish, Call.ListenBrainzToken("token"), Call.SignOut(ScrobbleService.ListenBrainz),
            Call.LyricsFetch(false), Call.SetDop(true), Call.SetDop(false), Call.PlayAt(3, 7), Call.PlayNextAt(5, 9),
            Call.PlayListing(Listing.AlbumTracks(4), 2, -1, 0, true), Call.FavoritesAdd(TrackSet.Ids(listOf(8, 7))),
            Call.FavoritesRemove(1, 13), Call.FavoritesMove(0, 2, 14), Call.EqOn(false), Call.EqPick("Room One"), Call.EqPreamp(-240),
            Call.EqFilterSet(0, EqPart.Type, 3), Call.EqAdd(EqFilter(EqFilterType.HighShelf, 8_000_000, -15, 70), true), Call.EqRemove(), Call.EqSave(true),
            Call.EqReset(), Call.EqDelete("夜"), Call.EqImport("Room One GraphicEQ.txt", "GraphicEQ: 20 0; 1000 -3", true),
            Call.EqUpdate("夜", true), Call.EqUpdate("Room One"), Call.EqExport("夜"), Call.EqRename("夜", "Room One"),
            Call.PlaylistRename(9, "夜"), Call.PhoneLyrics("Idol", "YOASOBI", 213_000),
            Call.LyricSource("netease", false), Call.LyricMove("lrclib", 1),
            Call.ArtistPhoto(true),
            Call.Sleep(45),
            Call.SetPlay(PlayPrefs(PlayThrough.Playlist, Listing.PlaylistTracks(8), ResumeMode.Track)),
            Call.SetPlay(PlayPrefs(PlayThrough.Folders, null, ResumeMode.Off)),
            Call.Delete(Kind.Album, 6, 3, 2), Call.Delete(Kind.Song, 7, 3, 1),
            Call.ArtBlock("fetch name:a 5", 9, true), Call.ArtUnblock("name:a", 5, false), Call.ArtSources(listOf("deezer", "commons"), listOf("commons")),
            Call.ArtKey("k"), Call.ArtClear(null), Call.ArtClear("deezer"),
            Call.ArtBrowse("宇多田", null, 360, ""), Call.ArtBrowse("A", "mb-1", 480, "utada"),
            Call.ArtOffer(4, 2, null, null, "A"), Call.ArtOffer(0, -1, "3.jpg", null, "A"), Call.ArtOffer(0, -1, null, "https://e.org/a.jpg", "宇多田"),
            Call.ArtStop(4), Call.ArtPick(5, 0, PickWindow(10, 20, 300, 400), "A", "mb-1", false), Call.ArtPick(5, 1, null, "宇多田", null, true),
            Call.ArtUndoPick("name:a", 7), Call.ArtTryAgain("mbid:mb-1", 8),
        )
        val REPLIES = listOf(
            Reply.Done, Reply.Flag(true), Reply.Flag(false), Reply.Id(3), Reply.Expired(4), Reply.Stale(5), Reply.Failed(Fault.Argument, "kind"),
            Reply.Failed(Fault.State, "state"), Reply.Failed(Fault.Busy, "library loading"), Reply.Failed(Fault.Refused, ""),
            Reply.Failed(Fault.NoCard, "card not available"), Reply.Failed(Fault.NoSpace, "no space"),
            Reply.Eq(EqAnswer.Done, "Preset 1", emptyList()), Reply.Eq(EqAnswer.Refused, null, listOf("line 2 skipped", "no valid filters")),
            Reply.Eq(EqAnswer.NoSpace, null, emptyList()), Reply.Eq(EqAnswer.Failed, "Preset 2", emptyList()), Reply.Eq(EqAnswer.Fitting, null, emptyList()),
            Reply.Eq(EqAnswer.Done, "夜 ParametricEQ.txt", emptyList(), "Preamp: 0.0 dB\nFilter 1: OFF\n"),
            Reply.Text("https://www.last.fm/api/auth/"), Reply.Text(null),
            Reply.Deleted(DelAnswer.Done, 0), Reply.Deleted(DelAnswer.Partly, 2), Reply.Deleted(DelAnswer.NoWrite, 1), Reply.Deleted(DelAnswer.Running, 1),
            Reply.Lyric("[00:01.00]夜", "lrclib"), Reply.Lyric(null, null), Reply.Number(4),
            Reply.Offers(6, listOf(PickOffer("full", "deezer", "宇多田", 1000, 1000, PickWindow(0, 0, 1000, 1000), 410), PickOffer("artist", "artist photo", "A", 360, 640, null, null))),
            Reply.Offers(7, emptyList(), "too small"),
        ) + Renamed.entries.map { Reply.Renamed(it) }
        val ITEMS = listOf(
            Item.Generation(2, false), Item.Generation(2, true),
            Item.Roots(listOf(Root(1, "content://tree/a", true), Root(0, "content://tree/b", false))), Item.Roots(emptyList()),
            Item.ScanState(ScanProgress(false, 41, true, 2)), Item.ScanState(ScanProgress(true, 6, false, 1, 9, 8, false)), Item.QuickplayRevision(3), Item.FavoritesRevision(4), Item.PlaylistsRevision(5),
            Item.SoundState(SOUNDS[0]), Item.SoundState(SOUNDS[1]), Item.EqState(EqView(), EqView()),
            Item.EqState(
                EqView(true, "custom", listOf("Room One"), EqCurve(0, listOf(EqFilter(EqFilterType.Peak, 1_000_000, 0, 140))), false, EqLevels(2, 0, 3, false, 0, 0, -10, 5, true), "Room One"),
                EqView(false, "Room One", listOf("Room One"), levels = EqLevels(2, 0, 3, false, 0, 0, -10, 5, true)),
            ),
            Item.ScrobbleState(ScrobbleView(false, "", true, "brook", 0, "", "offline", false, true)), Item.LyricsState(false, 2), Item.LyricsState(true, 3, 4), Item.LyricsState(true, 3, 4, listOf("lrclib" to false, "netease" to true)),
            Item.DacState(true, null), Item.DacState(false, true), Item.DacState(false, false, "replug the dac"),
            Item.OutputsState(Outputs(listOf(Output.System, Output.BitPerfect, Output.Usb), "dac", false, true, "no permission", null)),
            Item.OutputsState(Outputs()), Item.PhotoState(true, 2), Item.PhotoState(false, 0),
            Item.PlayState(PlayPrefs()), Item.PlayState(PlayPrefs(PlayThrough.Library, Listing.Favorites, ResumeMode.Track)),
            Item.ArtState(ArtView(1, 2, 3)), Item.ArtState(ArtView(0, 0, 4, listOf(ArtSource("commons", "commons", true), ArtSource("fanarttv", "fanart.tv", false, true)))),
            Item.BrowseState(3, 9),
        )
        val QUERIES = listOf(
            Query.Rows(Listing.Songs, 0, 500), Query.Sections(Listing.Artists), Query.Jump(Listing.Albums, 37, 20),
            Query.IndexOf(Listing.Pins, Kind.Artist, 4), Query.Info(1), Query.Ids(2), Query.Pinned(Kind.Song, 3), Query.ArtOf(4),
            Query.Favorite(5), Query.Offset(6), Query.LyricText(7), Query.DeleteOffer(9), Query.Deleting(Kind.Album, 9),
            Query.Deleting(Kind.Song, -3),
        )
        val ANSWERS = listOf(
            Answer.Paged(Page(2, 0, 5, ROWS, 7L shl 32 or 3)), Answer.Paged(null), Answer.Index(3), Answer.Index(null),
            Answer.Info(TrackInfo("Music/Tones/01 a.mp3", listOf("mp3", "44100 hz"))), Answer.Info(null),
            Answer.Ids(TrackIds(listOf(1, -1), 2, null, listOf(4, 5))), Answer.Ids(null),
            Answer.Flag(true), Answer.Art(ArtRef.Cover(1, "cover.jpg")), Answer.Art(null), Answer.Number(-250), Answer.Text("lyrics"),
            Answer.Text(null), Answer.Offer(DeleteOffer(3, -5)), Answer.Offer(DeleteOffer(1, null)), Answer.Offer(null),
        )
    }
}
