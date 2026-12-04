package net.seilent.funeplayer.engine

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.seilent.funekit.artist.AppPair
import net.seilent.funekit.artist.Lrclib
import net.seilent.funekit.artist.LyricSources
import net.seilent.funekit.artist.LyricStore
import net.seilent.funekit.core.PlayEntry
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.EngineEvent
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Page
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.Row
import net.seilent.funekit.api.ScrobbleService
import net.seilent.funekit.api.engine.Crossfeed
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.Outputs
import net.seilent.funekit.api.engine.ReplayGain
import net.seilent.funekit.api.engine.Sound
import net.seilent.funekit.api.engine.Tube
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.EventP
import net.seilent.funeplayer.wire.Fault
import net.seilent.funeplayer.wire.IFune
import net.seilent.funeplayer.wire.IFuneListener
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.ItemP
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Reply
import net.seilent.funeplayer.wire.ReplyP
import net.seilent.funeplayer.wire.StateP
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Delayed
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FeaturesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val http = FakeHttp()
    private val scrobbleExec = Steps { clock }
    private val lyricsExec = Steps { clock }
    private val seen = CopyOnWriteArrayList<NativeEvent>()
    private val inner = Stub()
    private val asked = CopyOnWriteArrayList<PlayerLyrics.Ask>()
    private var plays = emptyList<PlayEntry>()
    private val lines = CopyOnWriteArrayList<String>()

    @Volatile
    private var playsHold: CountDownLatch? = null

    @Volatile
    private var playsFail: Exception? = null

    @Volatile
    private var storeFails: IOException? = null

    @Volatile
    private var clock = 0L

    private val stored = ConcurrentHashMap<Long, String>()

    private val deleted = CopyOnWriteArrayList<Long>()

    private val facts = Facts()

    private val breakers = LyricBreakers { clock }

    @Volatile
    private var chain: (PlayerLyrics.Ask) -> PlayerLyrics.Found = { asked += it; PlayerLyrics.Found.Miss }

    private var choice: SourceChoice? = null

    private var second: SecondLyrics? = null

    private var offered = OfferSet(true, true, true)

    @Volatile
    private var fetchPref = false

    @Volatile
    private var onSeen: (NativeEvent) -> Unit = {}

    private val features by lazy {
        built.also {
            it.listen { e ->
                seen += e
                onSeen(e)
            }
        }
    }

    private val built by lazy { build(scrobbleExec, lyricsExec) }

    private fun build(scrobbles: ScheduledExecutorService, lyrics: ScheduledExecutorService): Features {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(Scrobbles.PREFS, Context.MODE_PRIVATE)
        prefs.edit().putBoolean("lastfm", true).putString("lastfmUser", "aster").putString("lastfmSession", "sk1").commit()
        val dir = tmp.newFolder("scrobble")
        return Features(
            inner, ::read, { storeFails?.let { throw it }; Scrobbles(prefs, dir, http, PAIR, "1", dirSync = {}) }, { Scrobbles.stored(prefs, PAIR) },
            { t, text -> stored[t] = text; true }, { t -> deleted += t; stored.remove(t); true }, { fetchPref }, { fetchPref = it }, { chain(it) }, breakers,
            scrobbles, lyrics, { clock }, { WALL_MS }, log = { lines += it }, facts = facts, choice = choice, second = second,
            offered = offered,
        )
    }

    private fun read(log: Long, after: Long): Plays {
        playsHold?.await(WAIT_S, TimeUnit.SECONDS)
        playsFail?.let { throw it }
        return Plays(LOG, false, plays.filter { log != LOG || it.seq > after })
    }

    @After
    fun stop() {
        scrobbleExec.shutdownNow()
        lyricsExec.shutdownNow()
    }

    private fun idle() {
        do {
            val ran = scrobbleExec.run() or lyricsExec.run()
        } while (ran)
    }

    @Test
    fun scrobbleCallsStayInThePlayerAndAnswerAfterTheirView() {
        features.post(5, Call.ScrobbleOn(ScrobbleService.ListenBrainz, true))
        idle()
        val done = seen.indexOfFirst { it is NativeEvent.Done && it.id == 5L }
        assertEquals(Reply.Done, (seen[done] as NativeEvent.Done).reply)
        val view = seen[done - 1] as NativeEvent.Change
        assertTrue((view.item as Item.ScrobbleState).view.listenBrainz)
        assertTrue(inner.posted.isEmpty())
        features.post(6, Call.Pause)
        assertEquals(listOf(6L to Call.Pause), inner.posted)
        assertTrue(features.items().any { it is Item.ScrobbleState && it.view.listenBrainz })
    }

    @Test
    fun theLyricsFetchSwitchAnswersWithItsState() {
        features.post(7, Call.LyricsFetch(true))
        idle()
        val done = seen.indexOfFirst { it is NativeEvent.Done && it.id == 7L }
        assertEquals(Item.LyricsState(true, 0), (seen[done - 1] as NativeEvent.Change).item)
        assertTrue(features.lyrics.fetch)
    }

    @Test
    fun aFeaturesCallThatThrowsAnswersAnInternalFault() {
        features.post(8, Call.ListenBrainzToken("throws"))
        idle()
        assertEquals(listOf(NativeEvent.Done(8, Reply.Failed(Fault.Internal, "threw"))), seen.filterIsInstance<NativeEvent.Done>())
        assertEquals(listOf("features call 8: java.lang.Exception: threw"), lines.filter { it.startsWith("features call") })
    }

    @Test
    fun aCallQueuedBehindAFailedTaskStillAnswers() = runBlocking {
        val stops = CopyOnWriteArrayList<String>()
        val scrobbles = stopping("fp-scrobble", { m, _ -> stops += m })
        val lyrics = stopping("fp-lyrics", { m, _ -> stops += m })
        try {
            playsHold = CountDownLatch(1)
            playsFail = IllegalStateException("plays")
            val f = build(scrobbles, lyrics)
            f.listen { e -> seen += e }
            f.post(5, Call.ScrobbleOn(ScrobbleService.ListenBrainz, true))
            playsHold?.countDown()
            withTimeout(5_000) { while (seen.none { it is NativeEvent.Done && it.id == 5L }) delay(10) }
            assertEquals(Reply.Done, seen.filterIsInstance<NativeEvent.Done>().single { it.id == 5L }.reply)
            assertEquals(listOf("fp-scrobble stopped"), stops)
            assertTrue(scrobbles.isShutdown)
        } finally {
            scrobbles.shutdownNow()
            lyrics.shutdownNow()
        }
    }

    @Test
    fun aStoppedExecutorRefusesItsCallsAndTakesNoTask() {
        features
        idle()
        scrobbleExec.shutdown()
        lyricsExec.shutdown()
        val tasks = scrobbleExec.executes + lyricsExec.executes
        features.post(5, Call.ScrobbleOn(ScrobbleService.ListenBrainz, true))
        assertEquals(NativeEvent.Done(5, Reply.Failed(Fault.Refused, "stopped")), seen.last())
        inner.emit(NativeEvent.State(PlayerState(queueSize = 1, index = 0, track = TRACK, playing = true)))
        assertEquals(tasks, scrobbleExec.executes + lyricsExec.executes)
    }

    @Test
    fun aScrobbleStoreThatCannotBeReadFailsTheDrainAndRefusesItsCalls() {
        storeFails = IOException("queue")
        features
        idle()
        assertEquals(listOf("scrobble store: java.io.IOException: queue"), lines.filter { it.startsWith("scrobble store") })
        assertEquals(listOf(30_000L), scrobbleExec.due())
        features.post(9, Call.ScrobbleOn(ScrobbleService.LastFm, false))
        idle()
        val done = seen.indexOfFirst { it is NativeEvent.Done && it.id == 9L }
        assertEquals(Reply.Failed(Fault.Refused, "scrobbles not readable"), (seen[done] as NativeEvent.Done).reply)
        val view = ((seen[done - 1] as NativeEvent.Change).item as Item.ScrobbleState).view
        assertTrue(view.lastFm)
        assertEquals("aster", view.lastFmUser)
    }

    @Test
    fun aQueueRowReadThatThrowsFailsPlainly() {
        features
        idle()
        val broken = IllegalStateException("rows")
        inner.rowsFail = broken
        inner.emit(NativeEvent.State(PlayerState(queueSize = 1, index = 0, track = TRACK, playing = true)))
        inner.emit(NativeEvent.Event(EngineEvent.Started(TRACK)))
        assertSame(broken, assertThrows(IllegalStateException::class.java) { idle() })
    }

    @Test
    fun aLyricTextReadThatThrowsFailsPlainly() {
        features.post(8, Call.LyricsFetch(true))
        idle()
        val playing = PlayerState(queueSize = 1, index = 0, track = TRACK, playing = true)
        inner.emit(NativeEvent.State(playing))
        idle()
        val broken = IllegalStateException("lyric text")
        inner.lyricFail = broken
        clock = PlayerLyrics.SETTLE_MS
        inner.emit(NativeEvent.State(playing))
        assertSame(broken, assertThrows(IllegalStateException::class.java) { idle() })
    }

    @Test
    fun aPlayLogReadThatThrowsFailsTheDrainPlainly() {
        features
        idle()
        val broken = IllegalStateException("plays")
        playsFail = broken
        inner.emit(NativeEvent.Change(Item.QuickplayRevision(1)))
        assertSame(broken, assertThrows(IllegalStateException::class.java) { idle() })
    }

    @Test
    fun aTrackStartSendsNowPlayingWithItsQueueRowOnceUntilItEnds() {
        features
        inner.emit(NativeEvent.State(PlayerState(queueSize = 1, index = 0, track = TRACK, playing = true)))
        inner.emit(NativeEvent.Event(EngineEvent.Started(TRACK)))
        inner.emit(NativeEvent.Event(EngineEvent.Started(TRACK)))
        idle()
        val now = http.posts.filter { "method=track.updateNowPlaying" in it }
        assertEquals(1, now.size)
        assertTrue("track=Slow%20Comet" in now[0] && "artist=Aster" in now[0] && "album=Amber%20Field" in now[0] && "duration=200" in now[0])
        inner.emit(NativeEvent.Event(EngineEvent.Ended(TRACK)))
        inner.emit(NativeEvent.Event(EngineEvent.Started(TRACK)))
        idle()
        assertEquals(2, http.posts.count { "method=track.updateNowPlaying" in it })
    }

    @Test
    fun aShortTrackSendsNoNowPlaying() {
        features
        inner.row = inner.row.copy(durationMs = 30_000)
        inner.emit(NativeEvent.State(PlayerState(queueSize = 1, index = 0, track = TRACK, playing = true)))
        inner.emit(NativeEvent.Event(EngineEvent.Started(TRACK)))
        idle()
        assertTrue(http.posts.none { "method=track.updateNowPlaying" in it })
    }

    @Test
    fun aQuickplayRevisionDrainsThePlayLogIntoTheQueueAndSendsIt() {
        features
        idle()
        plays = listOf(PlayEntry(1, System.currentTimeMillis() / 1000 - 300, 200_000, "Slow Comet", "Aster", zoneS = 0))
        inner.emit(NativeEvent.Change(Item.QuickplayRevision(1)))
        idle()
        assertEquals(1, http.posts.count { "method=track.scrobble" in it })
        inner.emit(NativeEvent.Change(Item.QuickplayRevision(2)))
        idle()
        assertEquals(1, http.posts.count { "method=track.scrobble" in it })
    }

    @Test
    fun aSettledTrackWithNoSyncedLocalLyricsIsAskedAndOneWithThemIsNot() {
        features.post(8, Call.LyricsFetch(true))
        idle()
        val playing = PlayerState(queueSize = 1, index = 0, track = TRACK, playing = true)
        inner.emit(NativeEvent.State(playing))
        idle()
        assertTrue(asked.isEmpty())
        clock = PlayerLyrics.SETTLE_MS
        inner.emit(NativeEvent.State(playing))
        idle()
        assertEquals(listOf(PlayerLyrics.Ask(TRACK, 200_000, "Slow Comet", "Aster", "Amber Field")), asked)
        inner.lyrics = "[00:01.00]beside line"
        inner.row = inner.row.copy(id = TRACK + 1)
        val next = playing.copy(track = TRACK + 1)
        inner.emit(NativeEvent.State(next))
        idle()
        clock += PlayerLyrics.SETTLE_MS
        inner.emit(NativeEvent.State(next))
        idle()
        assertEquals(TRACK + 1, features.lyrics.settled)
        assertEquals(1, asked.size)
    }

    @Test
    fun theNextFiveQueuedTracksAreAskedAfterThePlayingOne() {
        inner.ahead = (1..6).map { Row(TRACK + it, Kind.Song, "Song $it", "Aster", null, durationMs = 200_000, album = "Amber Field") }
        inner.texts[TRACK + 2] = "[00:01.00]beside line"
        features.post(8, Call.LyricsFetch(true))
        idle()
        val playing = PlayerState(queueSize = 7, index = 0, track = TRACK, playing = true)
        inner.emit(NativeEvent.State(playing))
        idle()
        clock = PlayerLyrics.SETTLE_MS
        inner.emit(NativeEvent.State(playing))
        idle()
        val tracks = asked.map { it.track }
        assertEquals("the next five are asked", listOf(TRACK, TRACK + 1, TRACK + 3, TRACK + 4, TRACK + 5), tracks.filter { it != TRACK + 2 })
        assertTrue("an ahead track with synced local lyrics is not asked", TRACK + 2 !in tracks)
    }

    @Test
    fun withFetchNotOfferedTheSettleAndItsNextFiveAskNothing() {
        fetchPref = true
        offered = OfferSet(true, true, false)
        inner.ahead = (1..6).map { Row(TRACK + it, Kind.Song, "Song $it", "Aster", null, durationMs = 200_000, album = "Amber Field") }
        val playing = PlayerState(queueSize = 7, index = 0, track = TRACK, playing = true)
        features
        idle()
        inner.emit(NativeEvent.State(playing))
        idle()
        clock = PlayerLyrics.SETTLE_MS
        inner.emit(NativeEvent.State(playing))
        idle()
        assertEquals("the settle asks nothing while fetch is not offered", emptyList<Long>(), asked.map { it.track })
        assertFalse(features.lyrics.fetch)
        fetchPref = false
        features.post(8, Call.LyricsFetch(true))
        idle()
        inner.emit(NativeEvent.State(playing))
        idle()
        assertTrue("the switch keeps its pref", fetchPref)
        assertEquals("the switch turned on asks nothing while fetch is not offered", emptyList<Long>(), asked.map { it.track })
        features.online()
        idle()
        assertTrue(asked.isEmpty())
        features.offersChanged(OfferSet(true, true, true))
        idle()
        inner.emit(NativeEvent.State(playing))
        idle()
        assertEquals("an offer turned on asks the track and its next five", (0L..5L).map { TRACK + it }, asked.map { it.track })
        features.offersChanged(OfferSet(true, true, false))
        idle()
        assertFalse(features.lyrics.fetch)
        asked.clear()
        val next = PlayerState(queueSize = 7, index = 1, track = TRACK + 1, playing = true)
        inner.emit(NativeEvent.State(next))
        idle()
        clock += PlayerLyrics.SETTLE_MS
        inner.emit(NativeEvent.State(next))
        idle()
        assertTrue("a settle after the offer turned off asks nothing", asked.isEmpty())
    }

    @Test
    fun aNetworkChangeResumesAPausedSource() {
        val requests = CopyOnWriteArrayList<Lrclib.Query>()
        chain = { PlayerLyrics.ask(it, LyricSources(), { q -> requests += q; null }, null, breakers::open, breakers::result) }
        repeat(LyricBreakers.TRIP) { breakers.result(LyricSources.LRCLIB, true) }
        features.post(8, Call.LyricsFetch(true))
        idle()
        val playing = PlayerState(queueSize = 1, index = 0, track = TRACK, playing = true)
        inner.emit(NativeEvent.State(playing))
        idle()
        clock = PlayerLyrics.SETTLE_MS
        inner.emit(NativeEvent.State(playing))
        idle()
        assertTrue("premise: the paused source is not asked", requests.isEmpty())
        assertEquals(PlayerLyrics.Kind.Unavailable, features.lyrics.entry(TRACK)?.kind)
        features.online()
        idle()
        assertEquals("a network change asks it again", 1, requests.size)
        repeat(LyricBreakers.TRIP) { breakers.result(LyricSources.LRCLIB, true) }
        val closed = CopyOnWriteArrayList<Boolean>()
        onSeen = { e -> ((e as? NativeEvent.Change)?.item as? Item.LyricsState)?.let { if (it.online == 2L) closed += !breakers.open(LyricSources.LRCLIB) } }
        lyricsExec.direct = true
        features.online()
        lyricsExec.direct = false
        assertEquals("the online count arrives with the source closed", listOf(true), closed.take(1))
    }

    @Test
    fun aSourceOffOrMovedIsStoredAndAsksAgain() {
        val kept = CopyOnWriteArrayList<LyricSources>()
        choice = SourceChoice(LyricSources(lrclib = true, netease = true)) { kept += it }
        features.post(8, Call.LyricsFetch(true))
        idle()
        val playing = PlayerState(queueSize = 1, index = 0, track = TRACK, playing = true)
        inner.emit(NativeEvent.State(playing))
        idle()
        clock = PlayerLyrics.SETTLE_MS
        inner.emit(NativeEvent.State(playing))
        idle()
        assertEquals("premise: the settled track is asked once", 1, asked.size)
        features.post(9, Call.LyricSource(LyricSources.NETEASE, false))
        idle()
        assertEquals(NativeEvent.Done(9, Reply.Done), seen.filterIsInstance<NativeEvent.Done>().last())
        assertEquals(LyricSources(lrclib = true, netease = false), kept.last())
        assertEquals("a source off asks its misses again", 2, asked.size)
        val item = seen.mapNotNull { (it as? NativeEvent.Change)?.item as? Item.LyricsState }.last()
        assertEquals(listOf(LyricSources.LRCLIB to true, LyricSources.NETEASE to false), item.sources)
        features.post(10, Call.LyricMove(LyricSources.NETEASE, -1))
        idle()
        assertEquals(listOf(LyricSources.NETEASE, LyricSources.LRCLIB), kept.last().order)
        assertEquals("a move asks the misses again", 3, asked.size)
        features.post(11, Call.LyricSource("youtube", true))
        idle()
        assertEquals(NativeEvent.Done(11, Reply.Failed(Fault.Argument, "source youtube")), seen.filterIsInstance<NativeEvent.Done>().last())
        assertTrue(inner.posted.isEmpty())
    }

    private fun marks(marks: ConcurrentHashMap<String, String>, unmarked: MutableList<String>) = object : SecondLyrics {
        override val version = 1

        override fun get(q: Lrclib.Query, store: LyricStore): Lrclib.Found? = null

        override fun sweep() = true

        override fun marked(key: String): String? = marks[key]

        override fun unmark(keys: Collection<String>) {
            keys.forEach { marks.remove(it) }
            unmarked += keys
        }
    }

    private fun settleQueue(size: Int) {
        features.post(8, Call.LyricsFetch(true))
        idle()
        val playing = PlayerState(queueSize = size, index = 0, track = TRACK, playing = true)
        inner.emit(NativeEvent.State(playing))
        idle()
        clock = PlayerLyrics.SETTLE_MS
        inner.emit(NativeEvent.State(playing))
        idle()
    }

    @Test
    fun aMarkedCopyIsReplacedOrDeleted() {
        val marks = ConcurrentHashMap<String, String>()
        val unmarked = CopyOnWriteArrayList<String>()
        second = marks(marks, unmarked)
        inner.ahead = (1..2).map { Row(TRACK + it, Kind.Song, "Song $it", "Aster", null, durationMs = 200_000, album = "Amber Field") }
        val keys = (1..2).map { Lrclib.Query("Song $it", "Aster", "Amber Field", 200_000).key }
        for (k in keys) marks[k] = "han"
        inner.texts[TRACK + 1] = "[00:01.00]marked line"
        inner.texts[TRACK + 2] = "[00:01.00]marked line"
        chain = {
            asked += it
            if (it.track == TRACK + 2) PlayerLyrics.Found.Copy("[00:01.00]new line", LyricSources.LRCLIB) else PlayerLyrics.Found.Miss
        }
        settleQueue(3)
        assertEquals("the playing track's fetch goes before the ahead replaces", listOf(TRACK, TRACK + 1, TRACK + 2), asked.map { it.track })
        assertEquals("no copy deletes it", listOf(TRACK + 1), deleted.toList())
        assertEquals("[00:01.00]new line", stored[TRACK + 2])
        assertEquals(keys, unmarked.toList())
        assertTrue(marks.isEmpty())
    }

    @Test
    fun aMarkedPlayingRowIsReplacedFirst() {
        val marks = ConcurrentHashMap<String, String>()
        val unmarked = CopyOnWriteArrayList<String>()
        second = marks(marks, unmarked)
        inner.ahead = (1..2).map { Row(TRACK + it, Kind.Song, "Song $it", "Aster", null, durationMs = 200_000, album = "Amber Field") }
        val playingKey = Lrclib.Query("Slow Comet", "Aster", "Amber Field", 200_000).key
        val aheadKey = Lrclib.Query("Song 1", "Aster", "Amber Field", 200_000).key
        marks[playingKey] = "han"
        marks[aheadKey] = "han"
        chain = { asked += it; PlayerLyrics.Found.Copy("[00:01.00]new line", LyricSources.LRCLIB) }
        settleQueue(3)
        assertEquals("the playing marked row is asked first", listOf(TRACK, TRACK + 2, TRACK + 1), asked.map { it.track })
        assertEquals(listOf(playingKey, aheadKey), unmarked.toList())
    }

    @Test
    fun aPlainReplaceWaitsForEverySource() {
        val marks = ConcurrentHashMap<String, String>()
        val unmarked = CopyOnWriteArrayList<String>()
        second = marks(marks, unmarked)
        val key = Lrclib.Query("Slow Comet", "Aster", "Amber Field", 200_000).key
        marks[key] = "han"
        stored[TRACK] = "[00:01.00]marked line"
        var down = true
        chain = { a ->
            asked += a
            PlayerLyrics.ask(
                a, LyricSources(lrclib = true, netease = true), { Lrclib.Found("plain words\n", false) },
                { if (down) throw IOException("down") else null }, breakers::open, breakers::result,
            )
        }
        settleQueue(1)
        assertEquals("premise: the marked playing row is asked", listOf(TRACK), asked.map { it.track })
        assertEquals("a failed source keeps the copy and the mark", listOf("[00:01.00]marked line", "han"), listOf(stored[TRACK], marks[key]))
        assertTrue(deleted.isEmpty())
        down = false
        features.online()
        idle()
        assertEquals("plain words\n", stored[TRACK])
        assertEquals(listOf(key), unmarked.toList())
    }

    @Test
    fun throughTheEngineTheStepFourCallsStayInThePlayerAndTheAttachSnapshotCarriesTheirItems() = runBlocking {
        val pub = Executors.newSingleThreadExecutor()
        val cmd = Executors.newSingleThreadExecutor()
        val scrobbles = Executors.newSingleThreadScheduledExecutor()
        val lyrics = Executors.newSingleThreadScheduledExecutor()
        val scope = CoroutineScope(SupervisorJob())
        try {
            val engine = FuneEngine(build(scrobbles, lyrics), scope, { System.nanoTime() }, cmd.asCoroutineDispatcher(), pub.asCoroutineDispatcher(), 60_000, 1)
            val calls = listOf(
                Call.ScrobbleOn(ScrobbleService.ListenBrainz, true), Call.LastFmStart, Call.LastFmFinish, Call.ListenBrainzToken("good"),
                Call.SignOut(ScrobbleService.LastFm), Call.LyricsFetch(true),
            )
            for (c in calls) assertTrue("$c", withTimeout(5_000) { engine.call(c) } !is Reply.Failed)
            assertTrue(inner.posted.isEmpty())
            assertEquals(Reply.Done, withTimeout(5_000) { engine.call(Call.Pause) })
            assertEquals(listOf(Call.Pause), inner.posted.map { it.second })
            val got = CopyOnWriteArrayList<Item>()
            val listener = object : IFuneListener.Stub() {
                override fun attached(seq: Long) {}

                override fun reply(id: Long, reply: ReplyP?) {}

                override fun state(state: StateP?) {}

                override fun event(seq: Long, event: EventP?) {}

                override fun flow(item: ItemP?) {
                    item?.let { got += it.value }
                }
            }
            IFune.Stub.asInterface(engine.binder).attach(listener)
            withTimeout(5_000) {
                while (got.none { it is Item.ScrobbleState && it.view.listenBrainz && it.view.listenBrainzUser == "brook" } ||
                    got.none { it == Item.LyricsState(true, 0) }
                ) delay(10)
            }
        } finally {
            scope.cancel()
            pub.shutdownNow()
            cmd.shutdownNow()
            scrobbles.shutdownNow()
            lyrics.shutdownNow()
        }
    }

    private class Steps(private val now: () -> Long) : AbstractExecutorService(), ScheduledExecutorService {
        private class Job(val at: Long, val seq: Long, val task: Runnable)

        private val jobs = ArrayList<Job>()
        private var seq = 0L
        private var down = false

        var executes = 0
            private set

        @Volatile
        var direct = false

        fun due(): List<Long> = synchronized(this) { jobs.map { it.at } }

        fun run(): Boolean {
            var ran = false
            while (true) {
                val job = synchronized(this) {
                    jobs.filter { it.at <= now() }.minWithOrNull(compareBy<Job>({ it.at }, { it.seq }))?.also { jobs.remove(it) }
                } ?: return ran
                job.task.run()
                ran = true
            }
        }

        private fun add(ms: Long, task: Runnable): ScheduledFuture<Unit> = synchronized(this) {
            if (down) throw RejectedExecutionException("stopped")
            jobs += Job(now() + ms, seq++, task)
            Pending
        }

        override fun execute(command: Runnable) {
            executes++
            if (direct) command.run() else add(0, command)
        }

        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> = add(unit.toMillis(delay), command)

        override fun <V> schedule(callable: Callable<V>, delay: Long, unit: TimeUnit): ScheduledFuture<V> =
            throw UnsupportedOperationException()

        override fun scheduleAtFixedRate(command: Runnable, initialDelay: Long, period: Long, unit: TimeUnit): ScheduledFuture<*> =
            throw UnsupportedOperationException()

        override fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
            throw UnsupportedOperationException()

        override fun shutdown() {
            synchronized(this) { down = true }
        }

        override fun shutdownNow(): List<Runnable> = synchronized(this) {
            down = true
            jobs.map { it.task }.also { jobs.clear() }
        }

        override fun isShutdown(): Boolean = synchronized(this) { down }

        override fun isTerminated(): Boolean = isShutdown

        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = isShutdown

        private object Pending : ScheduledFuture<Unit> {
            override fun getDelay(unit: TimeUnit): Long = 0

            override fun compareTo(other: Delayed): Int = 0

            override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false

            override fun isCancelled(): Boolean = false

            override fun isDone(): Boolean = false

            override fun get() = Unit

            override fun get(timeout: Long, unit: TimeUnit) = Unit
        }
    }

    @Test
    fun theDacStateFoldsIntoTheOfferedOutputsBeforeTheEngineSeesIt() {
        facts.view = UsbView(true, "Desk DAC", false)
        facts.perfect = true
        features
        inner.emit(NativeEvent.Change(Item.DacState(true, false)))
        val all = listOf(Output.System, Output.BitPerfect, Output.Usb)
        val want = Item.OutputsState(Outputs(all, "Desk DAC", true, true, UsbDac.NO_PERMISSION, false))
        val items = seen.filterIsInstance<NativeEvent.Change>().map { it.item }
        assertTrue(items.none { it is Item.DacState })
        assertEquals(want, items.last())
        assertEquals(listOf(want), features.items().filter { it is Item.OutputsState || it is Item.DacState })
        facts.view = UsbView(true, "Desk DAC", true)
        seen.clear()
        features.post(4, Call.Update(SOUND))
        val done = seen.indexOfFirst { it is NativeEvent.Done && it.id == 4L }
        assertEquals(Item.OutputsState(Outputs(all, "Desk DAC", true, false, null, false)), (seen[done - 1] as NativeEvent.Change).item)
        seen.clear()
        features.post(5, Call.Pause)
        assertTrue(seen.none { it is NativeEvent.Change })
        facts.view = UsbView()
        facts.perfect = false
        features.usbChanged()
        assertEquals(NativeEvent.Change(Item.OutputsState(Outputs(listOf(Output.System), null, true, false, null, false))), seen.last())
        inner.emit(NativeEvent.Change(Item.DacState(false, null)))
        assertEquals(NativeEvent.Change(Item.OutputsState(Outputs(listOf(Output.System)))), seen.last())
    }

    @Test
    fun usbDirectNotOfferedDropsUsbAndItsAskAndAnOffersChangePushesThem() {
        facts.view = UsbView(true, "Desk DAC", false)
        facts.perfect = true
        offered = OfferSet(true, false, true)
        features
        inner.emit(NativeEvent.Change(Item.DacState(true, false)))
        val noUsb = Item.OutputsState(Outputs(listOf(Output.System, Output.BitPerfect), null, true, false, null, false))
        assertEquals("usb direct not offered lists no usb and no ask", noUsb, seen.filterIsInstance<NativeEvent.Change>().last().item)
        features.post(4, Call.Update(SOUND.copy(output = Output.Usb)))
        assertEquals(NativeEvent.Done(4, Reply.Failed(Fault.Argument, "output not offered")), seen.last())
        assertTrue(inner.posted.isEmpty())
        features.offersChanged(OfferSet(true, true, true))
        val all = listOf(Output.System, Output.BitPerfect, Output.Usb)
        assertEquals(
            "an offer turned on pushes usb and its ask",
            NativeEvent.Change(Item.OutputsState(Outputs(all, "Desk DAC", true, true, UsbDac.NO_PERMISSION, false))),
            seen.last(),
        )
        features.offersChanged(OfferSet(true, false, true))
        assertEquals(NativeEvent.Change(noUsb), seen.last())
    }

    @Test
    fun anUpdateToAnOutputNotOfferedIsRefusedInThePlayerAndAKeptOnePasses() {
        features.post(4, Call.Update(SOUND.copy(output = Output.Usb)))
        assertEquals(NativeEvent.Done(4, Reply.Failed(Fault.Argument, "output not offered")), seen.last())
        assertTrue(inner.posted.isEmpty())
        features.post(5, Call.Update(SOUND.copy(crossfadeMs = 2000)))
        assertEquals(listOf(5L), inner.posted.map { it.first })
        facts.view = UsbView(true, "Desk DAC", true)
        features.post(6, Call.Update(SOUND.copy(output = Output.Usb)))
        assertEquals(listOf(5L, 6L), inner.posted.map { it.first })
        inner.emit(NativeEvent.Change(Item.SoundState(SOUND.copy(output = Output.Usb))))
        facts.view = UsbView()
        features.post(7, Call.Update(SOUND.copy(output = Output.Usb, crossfadeMs = 1000)))
        assertEquals(listOf(5L, 6L, 7L), inner.posted.map { it.first })
        features.post(8, Call.Update(SOUND.copy(output = Output.BitPerfect)))
        assertEquals(NativeEvent.Done(8, Reply.Failed(Fault.Argument, "output not offered")), seen.last())
    }

    private class Facts : OutputFacts {
        @Volatile
        var view = UsbView()

        @Volatile
        var perfect = false

        override fun bitPerfect(): Boolean = perfect

        override fun usb(): UsbView = view
    }

    private class Stub : Native {
        val posted = CopyOnWriteArrayList<Pair<Long, Call>>()
        private var sink: (NativeEvent) -> Unit = {}

        @Volatile
        var row = Row(TRACK, Kind.Song, "Slow Comet", "Aster", null, durationMs = 200_000, album = "Amber Field")

        @Volatile
        var ahead = emptyList<Row>()

        @Volatile
        var lyrics: String? = null

        val texts = ConcurrentHashMap<Long, String>()

        @Volatile
        var rowsFail: Exception? = null

        @Volatile
        var lyricFail: Exception? = null

        fun emit(e: NativeEvent) = sink(e)

        override fun listen(sink: (NativeEvent) -> Unit) {
            this.sink = sink
        }

        override fun post(id: Long, call: Call) {
            posted += id to call
            sink(NativeEvent.Done(id, Reply.Done))
        }

        override fun duck(on: Boolean) {}

        override fun state(): PlayerState = PlayerState()

        override fun items(): List<Item> = listOf(Item.Generation(1, true))

        override fun query(generation: Long, query: Query): Answer = when (query) {
            is Query.Rows -> {
                if (query.listing == Listing.Queue) rowsFail?.let { throw it }
                val queue = if (query.listing == Listing.Queue) listOf(row) + ahead else emptyList()
                Answer.Paged(Page(1, query.offset, queue.size, queue.drop(query.offset).take(query.count), 0))
            }
            is Query.LyricText -> {
                lyricFail?.let { throw it }
                Answer.Text(texts[query.track] ?: lyrics)
            }
            else -> Answer.Text(null)
        }

        override fun art(generation: Long, ref: ArtRef, maxSide: Int): ArtFile? = null
    }

    private companion object {
        const val LOG = 3L
        const val TRACK = 9L
        const val WALL_MS = 1_800_000_000_000L
        const val WAIT_S = 5L
        val SOUND = Sound(true, 0, ReplayGain.Off, 0f, Crossfeed.Off, 100, Tube.Off, Output.System, null, null, null)
        val PAIR = AppPair("0123456789abcdef0123456789abcdef", "fedcba9876543210fedcba9876543210")
    }
}
