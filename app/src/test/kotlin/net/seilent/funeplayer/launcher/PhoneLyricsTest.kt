package net.seilent.funeplayer.launcher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.artist.LyricSources
import net.seilent.funekit.core.Lrc
import net.seilent.funekit.screens.music.nowplaying.PhoneRepeat
import net.seilent.funekit.screens.music.nowplaying.PhoneTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PhoneLyricsTest {
    private val tasks = ArrayList<() -> Unit>()
    private val asks = ArrayList<PhoneLyrics.Ask>()
    private var answer: (PhoneLyrics.Ask) -> PhoneLyrics.Found = { PhoneLyrics.Found.Miss }
    private var pokes = 0
    private val p = PhoneLyrics({ tasks += it; true }, { asks += it; answer(it) }, { pokes++ })
    private var t = 10_000L

    private val synced = PhoneLyrics.Found.Copy("[00:01.00]one\n[00:02.00]two\n", LyricSources.LRCLIB)
    private val plain = PhoneLyrics.Found.Copy("one\ntwo\n", LyricSources.LRCLIB)

    private fun phone(title: String = "Idol", artist: String = "YOASOBI", durationMs: Long = 213_000) =
        PhoneTrack("Music", title, artist, "THE BOOK 3", true, false, durationMs, 0, 0, 1f, false, PhoneRepeat.Off, 0, 1, null)

    private val idol = PhoneKey("Idol", "YOASOBI")

    private fun settle(s: PhoneTrack? = phone(), shown: Boolean = true) {
        p.see(s, t, shown)
        t += PhoneLyrics.SETTLE_MS
        assertNull(p.see(s, t, shown))
    }

    private fun drain() {
        while (tasks.isNotEmpty()) tasks.removeAt(0)()
    }

    @Test
    fun aKeyIsAskedOnceAfterItSettles() {
        assertEquals(PhoneLyrics.SETTLE_MS, p.see(phone(), t, true))
        t += 400
        assertEquals(PhoneLyrics.SETTLE_MS - 400, p.see(phone(), t, true))
        assertNull(p.settled)
        t += PhoneLyrics.SETTLE_MS - 400
        assertNull(p.see(phone(), t, true))
        assertEquals(idol, p.settled)
        assertEquals(PhoneLyrics.Kind.Pending, p.entry(idol)!!.kind)
        assertNull(p.entry(idol)!!.follow)
        p.see(phone(), t, true)
        drain()
        assertEquals(listOf(PhoneLyrics.Ask(idol, 213_000)), asks)
        p.see(phone(), t + 5000, true)
        drain()
        assertEquals(1, asks.size)
    }

    @Test
    fun aNewerKeyRestartsTheSettle() {
        p.see(phone(artist = "Old Artist"), t, true)
        t += 400
        assertEquals(PhoneLyrics.SETTLE_MS, p.see(phone(), t, true))
        t += PhoneLyrics.SETTLE_MS
        p.see(phone(), t, true)
        drain()
        assertEquals(listOf(idol), asks.map { it.key })
    }

    @Test
    fun anEmptyTitleOrArtistMakesNoKey() {
        for (s in listOf(phone(title = ""), phone(artist = ""), null, phone(artist = " "))) {
            assertNull(p.see(s, t, true))
            t += 10_000
            assertNull(p.see(s, t, true))
            assertNull(p.settled)
        }
        drain()
        assertTrue(asks.isEmpty())
    }

    @Test
    fun nothingIsAskedWhileNotShown() {
        settle(shown = false)
        drain()
        assertTrue("nothing is asked while not shown", asks.isEmpty())
        assertNull(p.entry(idol))
        p.see(phone(), t, true)
        drain()
        assertEquals(1, asks.size)
    }

    @Test
    fun aSyncedCopyFollowsAndAPlainOneDoesNot() {
        answer = { synced }
        settle()
        drain()
        val e = p.entry(idol)!!
        assertEquals(PhoneLyrics.Kind.Copy, e.kind)
        assertTrue(e.has)
        assertEquals(true, e.follow)
        assertEquals(listOf(Lrc.Line(1000, "one"), Lrc.Line(2000, "two")), e.copy!!.lines)
        assertEquals(java.util.zip.CRC32().apply { update(synced.text.toByteArray()) }.value, e.crc)
        assertTrue(pokes > 0)
        answer = { plain }
        val other = phone(title = "Other")
        settle(other)
        drain()
        val o = p.entry(PhoneKey("Other", "YOASOBI"))!!
        assertTrue(o.has)
        assertEquals(false, o.follow)
        assertEquals(listOf("one", "two"), o.copy!!.plain)
    }

    @Test
    fun aMissAndAnUnavailableDoNotFollow() {
        settle()
        drain()
        assertEquals(PhoneLyrics.Kind.Miss, p.entry(idol)!!.kind)
        assertEquals(false, p.entry(idol)!!.follow)
        assertFalse(p.entry(idol)!!.has)
        answer = { PhoneLyrics.Found.Unavailable }
        settle(phone(title = "Other"))
        drain()
        assertEquals(PhoneLyrics.Kind.Unavailable, p.entry(PhoneKey("Other", "YOASOBI"))!!.kind)
        assertEquals(false, p.entry(PhoneKey("Other", "YOASOBI"))!!.follow)
    }

    @Test
    fun aThrowingChainIsUnavailable() {
        answer = { throw IllegalStateException("x") }
        settle()
        drain()
        assertEquals(PhoneLyrics.Kind.Unavailable, p.entry(idol)!!.kind)
    }

    @Test
    fun aThrownErrorIsUnavailableLoggedAndAskedAgainOnRetry() {
        val logs = ArrayList<String>()
        val q = PhoneLyrics({ tasks += it; true }, { asks += it; throw AssertionError("boom") }, {}) { logs += it }
        q.see(phone(), t, true)
        q.see(phone(), t + PhoneLyrics.SETTLE_MS, true)
        drain()
        assertEquals(PhoneLyrics.Kind.Unavailable, q.entry(idol)!!.kind)
        assertTrue(logs.toString(), logs.any { "AssertionError: boom" in it })
        q.retry()
        q.see(phone(), t + PhoneLyrics.SETTLE_MS, true)
        drain()
        assertEquals(2, asks.size)
    }

    @Test
    fun aCopyThatReturnsAfterItsSourceTurnsOffIsDroppedAndAskedAgain() {
        answer = {
            p.sources(LyricSources.LRCLIB)
            synced
        }
        settle()
        drain()
        assertNull(p.entry(idol))
        answer = { PhoneLyrics.Found.Miss }
        p.see(phone(), t, true)
        drain()
        assertEquals(2, asks.size)
        assertEquals(PhoneLyrics.Kind.Miss, p.entry(idol)!!.kind)
    }

    @Test
    fun aResultThatReturnsAfterAReorderIsDropped() {
        answer = {
            p.sources(null)
            PhoneLyrics.Found.Miss
        }
        settle()
        drain()
        assertNull(p.entry(idol))
        answer = { synced }
        p.see(phone(), t, true)
        drain()
        assertEquals(2, asks.size)
        assertTrue(p.entry(idol)!!.has)
    }

    @Test
    fun aCopyWithNothingParsedIsAMiss() {
        answer = { PhoneLyrics.Found.Copy("[ar:x]\n", LyricSources.LRCLIB) }
        settle()
        drain()
        assertEquals(PhoneLyrics.Kind.Miss, p.entry(idol)!!.kind)
    }

    @Test
    fun aWordTimedBodyGivesACopyOfCleanLines() {
        answer = { PhoneLyrics.Found.Copy("[00:12.00]<00:12.00>Hello <00:12.50>world<00:13.10>\n", LyricSources.LRCLIB) }
        settle()
        drain()
        assertEquals(listOf(Lrc.Line(12000, "Hello world")), p.entry(idol)!!.copy!!.lines)
        val exec = Executors.newSingleThreadScheduledExecutor()
        try {
            val kit = KitPhoneLyrics(p, { phone() }, MutableStateFlow(true), { false }, { t }, exec)
            assertEquals("[00:12.00]Hello world", runBlocking { kit.lyrics(phone()) })
        } finally {
            exec.shutdownNow()
        }
    }

    @Test
    fun anUnavailableIsAskedAgainOnRetryOnSourcesAndOnSettlingAgain() {
        answer = { PhoneLyrics.Found.Unavailable }
        settle()
        drain()
        p.see(phone(), t, true)
        drain()
        assertEquals(1, asks.size)
        p.retry()
        p.see(phone(), t, true)
        drain()
        assertEquals(2, asks.size)
        p.sources(null)
        p.see(phone(), t, true)
        drain()
        assertEquals(3, asks.size)
        settle(phone(title = "Other"))
        drain()
        assertEquals(4, asks.size)
        settle()
        drain()
        assertEquals(5, asks.size)
    }

    @Test
    fun sourcesClearMissesAndTheCopiesOfASourceTurnedOff() {
        answer = { synced }
        settle()
        drain()
        answer = { plain }
        settle(phone(title = "Other"))
        drain()
        answer = { PhoneLyrics.Found.Miss }
        settle(phone(title = "Third"))
        drain()
        p.sources(null)
        assertNull(p.entry(PhoneKey("Third", "YOASOBI")))
        assertTrue(p.entry(idol)!!.has)
        assertTrue(p.entry(PhoneKey("Other", "YOASOBI"))!!.has)
        p.sources(LyricSources.LRCLIB)
        assertNull(p.entry(idol))
        assertNull(p.entry(PhoneKey("Other", "YOASOBI")))
    }

    @Test
    fun aMissAtDurationZeroIsAskedOnceTheDurationArrivesAndOnceMoreOnAChange() {
        settle(phone(durationMs = 0))
        drain()
        assertEquals(0L, asks.single().durationMs)
        p.see(phone(durationMs = 0), t, true)
        drain()
        assertEquals(1, asks.size)
        p.see(phone(durationMs = 213_000), t, true)
        drain()
        assertEquals(listOf(0L, 213_000L), asks.map { it.durationMs })
        p.see(phone(durationMs = 213_000), t, true)
        drain()
        assertEquals(2, asks.size)
        p.see(phone(durationMs = 214_000), t, true)
        drain()
        p.see(phone(durationMs = 215_000), t, true)
        drain()
        assertEquals(listOf(0L, 213_000L, 214_000L), asks.map { it.durationMs })
    }

    @Test
    fun aStaleDurationMissIsAskedWhenTheRightOneArrives() {
        settle(phone(durationMs = 180_000))
        drain()
        p.see(phone(durationMs = 213_000), t, true)
        drain()
        assertEquals(listOf(180_000L, 213_000L), asks.map { it.durationMs })
    }

    @Test
    fun aCopyIsNeverAskedAgain() {
        answer = { synced }
        settle(phone(durationMs = 0))
        drain()
        p.see(phone(durationMs = 213_000), t, true)
        drain()
        assertEquals(1, asks.size)
    }

    @Test
    fun oneChainInFlightAndANewerKeyDropsAQueuedOlderOne() {
        settle()
        assertEquals(1, tasks.size)
        settle(phone(title = "Other"))
        assertEquals(1, tasks.size)
        assertNull(p.entry(idol))
        drain()
        assertEquals(listOf(PhoneKey("Other", "YOASOBI")), asks.map { it.key })
        assertEquals(PhoneLyrics.Kind.Miss, p.entry(PhoneKey("Other", "YOASOBI"))!!.kind)
    }

    @Test
    fun aRunningChainFinishesAndItsResultIsKept() {
        var during: (() -> Unit)? = null
        answer = {
            during?.invoke()
            synced
        }
        settle()
        during = {
            during = null
            settle(phone(title = "Other"))
        }
        drain()
        assertTrue(p.entry(idol)!!.has)
        assertEquals(listOf(idol, PhoneKey("Other", "YOASOBI")), asks.map { it.key })
    }

    @Test
    fun aRefusedRunIsUnavailable() {
        val q = PhoneLyrics({ false }, { asks += it; PhoneLyrics.Found.Miss }, {})
        q.see(phone(), t, true)
        q.see(phone(), t + PhoneLyrics.SETTLE_MS, true)
        assertEquals(PhoneLyrics.Kind.Unavailable, q.entry(idol)!!.kind)
    }

    @Test
    fun copiesAreBoundedAndOffsetsOutliveThem() {
        answer = { synced }
        p.offset(idol, 250)
        settle()
        drain()
        for (i in 0 until PhoneLyrics.COPIES) {
            settle(phone(title = "T$i"))
            drain()
        }
        assertNull(p.entry(idol))
        assertTrue(p.entry(PhoneKey("T0", "YOASOBI"))!!.has)
        assertEquals(250, p.offset(idol))
        for (i in 0 until PhoneLyrics.OFFSETS) p.offset(PhoneKey("O$i", "x"), i + 1)
        assertEquals(0, p.offset(idol))
        p.offset(PhoneKey("O1", "x"), 0)
        assertEquals(0, p.offset(PhoneKey("O1", "x")))
    }

    @Test
    fun aFetchThatEndsAfterTheShutdownPokesNothing() {
        val kitExec = Executors.newSingleThreadScheduledExecutor()
        val fetchExec = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val held = CountDownLatch(1)
        val escaped = CopyOnWriteArrayList<Throwable>()
        lateinit var kit: KitPhoneLyrics
        val q = PhoneLyrics(
            { task ->
                fetchExec.execute {
                    try {
                        task()
                    } catch (e: Throwable) {
                        escaped += e
                    }
                }
                true
            },
            {
                entered.countDown()
                held.await()
                PhoneLyrics.Found.Miss
            },
            { kit.poke() },
        )
        kit = KitPhoneLyrics(q, { phone() }, MutableStateFlow(true), { false }, { t }, kitExec)
        q.see(phone(), t, true)
        q.see(phone(), t + PhoneLyrics.SETTLE_MS, true)
        assertTrue("premise: the chain is held", entered.await(WAIT_S, TimeUnit.SECONDS))
        kit.shutdown()
        held.countDown()
        fetchExec.shutdown()
        assertTrue("premise: the fetch ends", fetchExec.awaitTermination(WAIT_S, TimeUnit.SECONDS))
        assertEquals("a fetch that ends after the shutdown pokes nothing", emptyList<Throwable>(), escaped.toList())
    }

    @Test
    fun leavingThePhoneTrackClearsTheSettledKey() {
        settle()
        assertEquals(idol, p.settled)
        p.see(null, t, true)
        assertNull(p.settled)
    }

    private companion object {
        const val WAIT_S = 5L
    }
}
