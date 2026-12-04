package net.seilent.funeplayer.engine

import android.content.Context
import net.seilent.funekit.artist.AppPair
import net.seilent.funekit.core.PlayEntry
import net.seilent.funekit.api.ScrobbleService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScrobblesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val http = FakeHttp()
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(Scrobbles.PREFS, Context.MODE_PRIVATE)

    private fun scrobbles(pair: AppPair = PAIR) = Scrobbles(prefs, tmp.root, http, pair, "1", dirSync = {})

    private fun entry(seq: Long) = PlayEntry(seq, System.currentTimeMillis() / 1000 - 600 + seq, 200_000, "song $seq", "Aster", zoneS = 0)

    private fun log(vararg seqs: Long) = { log: Long, after: Long -> Plays(LOG, false, seqs.filter { log != LOG || it > after }.map { entry(it) }) }

    @Test
    fun lastFmSignsInThroughTheAuthPageAndTheSessionExchange() {
        val s = scrobbles()
        val url = s.lastFmStart()
        assertEquals("https://www.last.fm/api/auth/?api_key=${PAIR.key}&token=t0k", url)
        assertTrue(s.view.signingIn)
        s.lastFmFinish()
        assertEquals("aster", s.view.lastFmUser)
        assertFalse(s.view.signingIn)
        assertNull(s.lastFmStart())
        s.signOut(ScrobbleService.LastFm)
        assertEquals("", s.view.lastFmUser)
    }

    @Test
    fun noAppKeyStartsNoSignIn() {
        val s = scrobbles(AppPair.EMPTY)
        assertNull(s.lastFmStart())
        assertFalse(s.view.appKey)
        assertTrue(http.posts.isEmpty())
    }

    @Test
    fun listenBrainzTakesAValidTokenOnly() {
        val s = scrobbles()
        assertFalse(s.listenBrainzToken("bad"))
        assertEquals(Scrobbles.INVALID, s.view.listenBrainzNote)
        assertTrue(s.listenBrainzToken("good"))
        assertEquals("brook", s.view.listenBrainzUser)
        assertEquals("", s.view.listenBrainzNote)
    }

    @Test
    fun playsWithEveryServiceOffMoveTheCursorAndAnOfflineScrobbleIsSentAfterReconnect() {
        val s = scrobbles()
        assertEquals(Scrobbles.Drained.Done, s.drain(log(1, 2)))
        assertEquals(0, s.view.queued)
        s.lastFmStart()
        s.lastFmFinish()
        s.enable(ScrobbleService.LastFm, true)
        assertTrue(s.view.lastFm)
        http.offline = true
        assertEquals(Scrobbles.Drained.Done, s.drain(log(1, 2, 3)))
        assertEquals(1, s.view.queued)
        http.offline = false
        s.flush()
        assertEquals(0, s.view.queued)
        val sent = http.posts.filter { "method=track.scrobble" in it }
        assertEquals(1, sent.size)
        assertTrue("track%5B0%5D=song%203" in sent[0])
        s.drain(log(1, 2, 3))
        assertEquals(1, http.posts.count { "method=track.scrobble" in it })
    }

    @Test
    fun aStoredPlayLogKeepsItsCursorUnderDap() {
        val s = scrobbles()
        assertTrue(s.listenBrainzToken("good"))
        s.enable(ScrobbleService.ListenBrainz, true)
        assertEquals(Scrobbles.Drained.Done, s.drain(log(1, 2)))
        assertTrue("dap\t7\t2" in File(tmp.root, "queue.tsv").readLines())
        var after = -1L
        s.drain { l, a -> after = a; Plays(l, false, emptyList()) }
        assertEquals(2L, after)
    }

    @Test
    fun seenPlayLogsKeepTheNewestSixteenCursorsUnderDap() {
        val s = scrobbles()
        for (l in 1L..17L) assertEquals(Scrobbles.Drained.Done, s.drain { _, _ -> Plays(l, false, listOf(entry(l))) })
        val dap = File(tmp.root, "queue.tsv").readLines().filter { it.startsWith("dap\t") }
        assertEquals((2L..17L).map { "dap\t${java.lang.Long.toHexString(it)}\t$it" }, dap)
        var after = -1L
        s.drain { l, a -> after = a; Plays(l, false, emptyList()) }
        assertEquals(17L, after)
    }

    @Test
    fun aPlayLogReadThatThrowsFailsPlainly() {
        val s = scrobbles()
        val broken = IllegalStateException("plays")
        assertSame(broken, assertThrows(IllegalStateException::class.java) { s.drain { _, _ -> throw broken } })
    }

    @Test
    fun aScrobblerThatThrowsOutsideItsStoreFailsPlainly() {
        val s = scrobbles()
        assertEquals(Scrobbles.Drained.Done, s.drain(log(1, 2)))
        s.lastFmStart()
        s.lastFmFinish()
        s.enable(ScrobbleService.LastFm, true)
        http.offline = true
        assertEquals(Scrobbles.Drained.Done, s.drain(log(1, 2, 3)))
        assertEquals(1, s.view.queued)
        http.offline = false
        val broken = RuntimeException("broken")
        http.broken = broken
        assertSame(broken, assertThrows(RuntimeException::class.java) { s.flush() })
    }

    private companion object {
        const val LOG = 7L
        val PAIR = AppPair("0123456789abcdef0123456789abcdef", "fedcba9876543210fedcba9876543210")
    }
}
