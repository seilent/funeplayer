package net.seilent.funeplayer.engine

import net.seilent.funekit.artist.Lrclib
import net.seilent.funekit.artist.LyricSources
import net.seilent.funekit.artist.LyricsFileException
import net.seilent.funekit.core.Lrc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PlayerLyricsTest {
    private val stored = HashMap<Long, String>()
    private val asked = ArrayList<PlayerLyrics.Ask>()
    private var answer: PlayerLyrics.Found = PlayerLyrics.Found.Miss
    private var pokes = 0

    private val tasks = ArrayList<() -> Unit>()

    private fun lyrics(
        fetch: Boolean = true,
        chain: (PlayerLyrics.Ask) -> PlayerLyrics.Found = { asked += it; answer },
        store: (Long, String) -> Boolean = { t, text -> stored[t] = text; true },
        run: (() -> Unit) -> Boolean = { it(); true },
    ) = PlayerLyrics(store, { stored.remove(it); true }, run, chain, { pokes++ }, fetch)

    private fun later() = lyrics(run = { tasks += it; true })

    private fun drain() {
        while (tasks.isNotEmpty()) tasks.removeAt(0)()
    }

    private fun ask(track: Long = TRACK, durationMs: Long = 200_000) = PlayerLyrics.Ask(track, durationMs, "Slow Comet", "Aster", "Amber Field")

    private fun settled(l: PlayerLyrics, track: Long = TRACK) {
        assertEquals(PlayerLyrics.SETTLE_MS, l.see(track, 0))
        assertEquals(1L, l.see(track, PlayerLyrics.SETTLE_MS - 1))
        assertNull(l.see(track, PlayerLyrics.SETTLE_MS))
        assertEquals(track, l.settled)
    }

    @Test
    fun aTrackSettlesAfterItsWaitAndAFoundCopyLandsInTheStore() {
        val l = lyrics()
        l.want(listOf(ask()))
        assertTrue(asked.isEmpty())
        settled(l)
        answer = PlayerLyrics.Found.Copy("[00:01.00]first line\n", LyricSources.LRCLIB)
        l.want(listOf(ask()))
        assertEquals(listOf(ask()), asked)
        assertEquals(mapOf(TRACK to "[00:01.00]first line\n"), stored)
        assertEquals(1L, l.revision)
        assertEquals(PlayerLyrics.Kind.Copy, l.entry(TRACK)?.kind)
        assertEquals(1, pokes)
        l.want(listOf(ask()))
        assertEquals(1, asked.size)
    }

    @Test
    fun aMissIsAskedAgainForAnotherDurationTwiceAtMost() {
        val l = lyrics()
        settled(l)
        l.want(listOf(ask(durationMs = 200_000)))
        l.want(listOf(ask(durationMs = 200_000)))
        l.want(listOf(ask(durationMs = 201_000)))
        l.want(listOf(ask(durationMs = 202_000)))
        l.want(listOf(ask(durationMs = 203_000)))
        assertEquals(3, asked.size)
        assertEquals(PlayerLyrics.Kind.Miss, l.entry(TRACK)?.kind)
        assertTrue(stored.isEmpty())
    }

    @Test
    fun anUnavailableAnswerIsAskedAgainAfterARetryAndNothingWhileFetchIsOff() {
        val l = lyrics(fetch = false)
        settled(l)
        l.want(listOf(ask()))
        assertTrue(asked.isEmpty())
        l.setFetch(true)
        answer = PlayerLyrics.Found.Unavailable
        l.want(listOf(ask()))
        l.want(listOf(ask()))
        assertEquals(1, asked.size)
        l.retry()
        l.want(listOf(ask()))
        assertEquals(2, asked.size)
    }

    @Test
    fun aCopyWithNoLinesIsAMissAndIsNotStored() {
        val l = lyrics()
        settled(l)
        answer = PlayerLyrics.Found.Copy("   \n", LyricSources.LRCLIB)
        l.want(listOf(ask()))
        assertEquals(PlayerLyrics.Kind.Miss, l.entry(TRACK)?.kind)
        assertTrue(stored.isEmpty())
        assertEquals(0L, l.revision)
    }

    @Test
    fun thePlayingTrackIsAskedBeforeTheAheadOnes() {
        val l = later()
        settled(l)
        l.want(listOf(ask(), ask(TRACK + 1), ask(TRACK + 2)))
        assertEquals("one ask runs at a time", 1, tasks.size)
        drain()
        assertEquals("the playing track is asked first", listOf(TRACK, TRACK + 1, TRACK + 2), asked.map { it.track })
        asked.clear()
        l.want(listOf(ask(TRACK + 3), ask(TRACK + 4), ask(TRACK + 5)))
        l.want(listOf(ask(TRACK + 6), ask(TRACK + 4), ask(TRACK + 5)))
        drain()
        assertEquals("a new playing track goes ahead of the kept ones", listOf(TRACK + 6, TRACK + 4, TRACK + 5), asked.map { it.track })
    }

    @Test
    fun anAskOutsideTheNewPlanIsDropped() {
        val l = later()
        settled(l)
        l.want(listOf(ask(), ask(TRACK + 1), ask(TRACK + 2)))
        l.want(listOf(ask(), ask(TRACK + 2)))
        drain()
        assertEquals("dropped", listOf(TRACK, TRACK + 2), asked.map { it.track })
        assertNull("a dropped ask leaves no entry", l.entry(TRACK + 1))
    }

    @Test
    fun aTrackDroppedFromThePlanAndBackIsAskedAgain() {
        val l = later()
        settled(l)
        l.want(listOf(ask(), ask(TRACK + 1)))
        l.want(listOf(ask()))
        l.want(listOf(ask(), ask(TRACK + 1)))
        drain()
        assertEquals("a track back in the plan is asked", listOf(TRACK, TRACK + 1), asked.map { it.track })
    }

    @Test
    fun sourcesClearMissesAndTheCopiesOfASourceTurnedOff() {
        val l = lyrics()
        settled(l)
        answer = PlayerLyrics.Found.Copy("[00:01.00]one\n", LyricSources.LRCLIB)
        l.want(listOf(ask()))
        answer = PlayerLyrics.Found.Copy("[00:01.00]ne\n", LyricSources.NETEASE)
        l.want(listOf(ask(TRACK + 1)))
        answer = PlayerLyrics.Found.Miss
        l.want(listOf(ask(TRACK + 2)))
        answer = PlayerLyrics.Found.Unavailable
        l.want(listOf(ask(TRACK + 3)))
        l.sources(null)
        assertNull(l.entry(TRACK + 2))
        assertNull(l.entry(TRACK + 3))
        assertEquals(PlayerLyrics.Kind.Copy, l.entry(TRACK)?.kind)
        assertEquals(PlayerLyrics.Kind.Copy, l.entry(TRACK + 1)?.kind)
        l.sources(LyricSources.NETEASE)
        assertNull(l.entry(TRACK + 1))
        assertEquals(PlayerLyrics.Kind.Copy, l.entry(TRACK)?.kind)
        l.sources(LyricSources.LRCLIB)
        assertNull(l.entry(TRACK))
    }

    private fun alone(sources: LyricSources, lrclib: (Lrclib.Query) -> Lrclib.Found?) = PlayerLyrics.ask(ask(), sources, lrclib, null, { false }, { _, _ -> })

    @Test
    fun theChainAnswersCopyMissOrUnavailable() {
        val synced = Lrclib.Found("[00:01.00]a", true)
        assertEquals(PlayerLyrics.Found.Copy("[00:01.00]a", LyricSources.LRCLIB), alone(LyricSources()) { synced })
        assertEquals(PlayerLyrics.Found.Miss, alone(LyricSources()) { null })
        assertEquals(PlayerLyrics.Found.Unavailable, alone(LyricSources()) { throw IOException("offline") })
        assertEquals(PlayerLyrics.Found.Unavailable, alone(LyricSources(lrclib = false)) { synced })
        val big = Lrclib.Found("[00:01.00]" + "a".repeat(64 shl 10), true)
        assertEquals(PlayerLyrics.Found.Miss, alone(LyricSources()) { big })
    }

    private val breakers = LyricBreakers { 0L }
    private val queries = ArrayList<Pair<String, Lrclib.Query>>()

    private fun chained(
        durationMs: Long,
        sources: LyricSources = LyricSources(lrclib = true, netease = true),
        lrclib: (Lrclib.Query) -> Lrclib.Found? = { null },
        netease: (Lrclib.Query) -> Lrclib.Found? = { null },
    ) = PlayerLyrics.ask(
        ask(durationMs = durationMs), sources, { queries += "lrclib" to it; lrclib(it) }, { queries += "netease" to it; netease(it) },
        breakers::open, breakers::result,
    )

    @Test
    fun aFailedSourceIsPausedAfterThreeFailuresAndAskedAgainAfterANetworkChange() {
        val down = { _: Lrclib.Query -> throw IOException("down") }
        repeat(LyricBreakers.TRIP) { assertEquals(PlayerLyrics.Found.Unavailable, chained(213_000, lrclib = down)) }
        assertTrue("three failures pause the source", breakers.open(LyricSources.LRCLIB))
        queries.clear()
        assertEquals(PlayerLyrics.Found.Unavailable, chained(213_000, lrclib = down))
        assertEquals("an open source is not asked", listOf("netease"), queries.map { it.first })
        breakers.network()
        queries.clear()
        assertEquals(PlayerLyrics.Found.Miss, chained(213_000))
        assertEquals("a network change asks it again", listOf("lrclib", "netease"), queries.map { it.first })
    }

    @Test
    fun aRefusedFetchCountsNoSourceFailure() {
        val refused = { _: Lrclib.Query -> throw FetchRefused("lrclib.net") }
        repeat(LyricBreakers.TRIP) { assertEquals(PlayerLyrics.Found.Unavailable, chained(213_000, lrclib = refused)) }
        assertFalse("a refused fetch pauses no source", breakers.open(LyricSources.LRCLIB))
        val down = { _: Lrclib.Query -> throw IOException("down") }
        repeat(LyricBreakers.TRIP) { chained(213_000, lrclib = down) }
        assertTrue("premise: three plain failures pause the source", breakers.open(LyricSources.LRCLIB))
    }

    @Test
    fun durationZeroSkipsNeteaseLeavesItsBreakerCountAndAsksLrclibWithNoDuration() {
        val down = { _: Lrclib.Query -> throw IOException("down") }
        repeat(2) { chained(213_000, netease = down) }
        queries.clear()
        assertEquals(PlayerLyrics.Found.Miss, chained(0))
        assertEquals(listOf("lrclib"), queries.map { it.first })
        assertNull(queries.single().second.durationMs)
        assertEquals("Slow Comet", queries.single().second.track)
        assertEquals("Amber Field", queries.single().second.album)
        assertFalse(breakers.open(LyricSources.NETEASE))
        chained(213_000, netease = down)
        assertTrue(breakers.open(LyricSources.NETEASE))
        queries.clear()
        assertEquals(PlayerLyrics.Found.Unavailable, chained(213_000))
        assertEquals(listOf("lrclib"), queries.map { it.first })
    }

    @Test
    fun bothSourcesAreAskedOnceTheDurationIsKnown() {
        assertEquals(PlayerLyrics.Found.Miss, chained(213_000))
        assertEquals(listOf("lrclib", "netease"), queries.map { it.first })
        assertEquals(213_000L, queries[1].second.durationMs)
    }

    @Test
    fun aFailureIsUnavailableAndSourcesOffOrAllOpenAskNothing() {
        assertEquals(PlayerLyrics.Found.Unavailable, chained(213_000, lrclib = { throw IOException("x") }))
        queries.clear()
        assertEquals(PlayerLyrics.Found.Unavailable, chained(213_000, LyricSources(lrclib = false, netease = false)))
        repeat(LyricBreakers.TRIP) { LyricSources.ORDER.forEach { breakers.result(it, true) } }
        assertEquals(PlayerLyrics.Found.Unavailable, chained(213_000))
        assertTrue(queries.isEmpty())
    }

    @Test
    fun aBodyOverTheCapIsAMissForThatSource() {
        val big = Lrclib.Found("[00:01.00]" + "a".repeat(Lrc.CAP), true)
        val small = Lrclib.Found("[00:01.00]ne\n", true, LyricSources.NETEASE)
        assertEquals(PlayerLyrics.Found.Copy(small.text, LyricSources.NETEASE), chained(213_000, lrclib = { big }, netease = { small }))
        assertEquals(PlayerLyrics.Found.Miss, chained(213_000, lrclib = { big }))
    }

    @Test
    fun aLyricStoreFailureIsUnavailable() {
        val l = lyrics(chain = { throw LyricsFileException("store") })
        settled(l)
        l.want(listOf(ask()))
        assertEquals(PlayerLyrics.Kind.Unavailable, l.entry(TRACK)?.kind)
    }

    @Test
    fun aChainThatThrowsAnythingElseFailsPlainly() {
        val broken = IllegalStateException("chain")
        val l = lyrics(chain = { throw broken })
        settled(l)
        assertSame(broken, assertThrows(IllegalStateException::class.java) { l.want(listOf(ask())) })
    }

    @Test
    fun aStoreThatThrowsFailsPlainly() {
        val broken = IllegalStateException("store")
        val l = lyrics(store = { _, _ -> throw broken })
        settled(l)
        answer = PlayerLyrics.Found.Copy("[00:01.00]first line\n", LyricSources.LRCLIB)
        assertSame(broken, assertThrows(IllegalStateException::class.java) { l.want(listOf(ask())) })
    }

    private companion object {
        const val TRACK = 42L
    }
}
