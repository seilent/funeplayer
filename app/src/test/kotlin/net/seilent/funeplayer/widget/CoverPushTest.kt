package net.seilent.funeplayer.widget

import android.appwidget.AppWidgetManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Parcel
import android.widget.RemoteViews
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Page
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.Row
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CoverPushTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val pkg = RuntimeEnvironment.getApplication().packageName
    private val ref = ArtRef.Embedded(7, 0, 0)

    private class Sent(val id: Int, val full: Boolean, val state: CoverState, val w: Int, val h: Int, val play: Boolean)

    private inner class Host : CoverHost {
        var ids = intArrayOf(1)
        val sizes = HashMap<Int, Pair<Int, Int>>()
        val sent = ArrayList<Sent>()
        var throws = 0
        var asked = 0
        private var last: Sent? = null

        override fun ids(): IntArray {
            asked++
            return ids
        }

        override fun dp(id: Int) = (sizes[id] ?: (948 to 1048)).let { it.first.toFloat() to it.second.toFloat() }

        var changes = 0
        var density = 1f

        override fun density(): CoverDensity.Pick {
            val changed = changes > 0
            if (changed) changes--
            return CoverDensity.Pick(density, changed)
        }

        override fun views(state: CoverState, widthPx: Int, heightPx: Int): RemoteViews {
            val clicks = CoverClicks.of(RuntimeEnvironment.getApplication(), state)
            last = Sent(0, true, state, widthPx, heightPx, clicks.play != null)
            return CoverViews.build(pkg, state, widthPx, heightPx, clicks = clicks)
        }

        override fun playViews(state: CoverState): RemoteViews {
            val clicks = CoverClicks.of(RuntimeEnvironment.getApplication(), state)
            last = Sent(0, false, state, 0, 0, clicks.play != null)
            return CoverViews.playState(pkg, state, clicks)
        }

        override fun full(id: Int, views: RemoteViews) = take(id, true, views)

        override fun partial(id: Int, views: RemoteViews) = take(id, false, views)

        private fun take(id: Int, full: Boolean, views: RemoteViews) {
            if (throws > 0) {
                throws--
                throw IllegalStateException("host")
            }
            val p = Parcel.obtain()
            try {
                views.writeToParcel(p, 0)
            } finally {
                p.recycle()
            }
            val l = last!!
            sent += Sent(id, full, l.state, l.w, l.h, l.play)
        }
    }

    private inner class Source(track: Long?, playing: Boolean = true, ready: Long = 1) : CoverSource {
        override val state = MutableStateFlow(PlayerState(queueSize = 3, queueRevision = 1, index = 0, track = track, playing = playing))
        override val ready = MutableStateFlow(ready)
        override val generation = 5L
        var rowId: Long? = null
        var revision: Long? = null
        var rowThrows = false
        var onPage: (() -> Unit)? = null
        var artThrows = false
        var arts = 0
        var cover: ByteArray? = png(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).also { it.eraseColor(Tok.color_tile.toInt()) })

        override fun page(generation: Long, index: Int): Page? {
            if (rowThrows) throw IllegalStateException("rows")
            onPage?.invoke()
            val s = state.value
            val id = rowId ?: s.track ?: return null
            return Page(generation, index, s.queueSize, listOf(Row(id, Kind.Song, "Title $id", "Artist $id", ref)), revision ?: s.queueRevision)
        }

        override fun art(generation: Long, ref: ArtRef, side: Int): ByteArray? {
            arts++
            if (artThrows) throw EOFException("art")
            return cover
        }

        fun track(t: Long?, playing: Boolean = state.value.playing) {
            state.value = state.value.copy(track = t, playing = playing, queueRevision = state.value.queueRevision + 1)
        }
    }

    private fun png(b: Bitmap): ByteArray = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 0, it) }.toByteArray()

    private val logs = ArrayList<String>()

    private val scopes = ArrayList<CoroutineScope>()

    @After
    fun cancel() {
        for (s in scopes) s.cancel()
    }

    private fun TestScope.push(host: Host, store: CoverStore = CoverStore(tmp.newFolder())): CoverPush {
        val d = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + d).also { scopes += it }
        return CoverPush(host, store, scope, d, d) { m, _ -> logs += m }
    }

    private fun TestScope.settle(host: Host, push: CoverPush, src: Source) {
        push.start(src)
        advanceUntilIdle()
        host.sent.clear()
    }

    @Test
    fun aBurstOfTrackChangesSendsOneFullUpdateAfterTheWait() = runTest {
        val host = Host()
        val src = Source(1)
        val push = push(host)
        settle(host, push, src)
        for (t in 2L..6L) {
            if (t > 2) advanceTimeBy(20)
            src.track(t)
            runCurrent()
        }
        advanceTimeBy(CoverPush.DEBOUNCE_MS - 1)
        runCurrent()
        assertEquals(0, host.sent.size)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(1, host.sent.size)
        assertTrue(host.sent[0].full)
        assertEquals(6L, host.sent[0].state.track)
    }

    @Test
    fun aPlayToggleSendsOnePartialAtOnceAndAPauseInsideTheWaitEndsOnPlay() = runTest {
        val host = Host()
        val src = Source(1)
        val push = push(host)
        settle(host, push, src)
        src.state.value = src.state.value.copy(playing = false)
        runCurrent()
        assertEquals(1, host.sent.size)
        assertFalse(host.sent[0].full)
        assertFalse(host.sent[0].state.playing)
        host.sent.clear()
        src.track(2, playing = true)
        runCurrent()
        src.state.value = src.state.value.copy(playing = false)
        advanceUntilIdle()
        assertTrue(host.sent.last().full)
        assertEquals(2L, host.sent.last().state.track)
        assertFalse(host.sent.last().state.playing)
    }

    @Test
    fun aChangedCoverDensityWantsAFullUpdateOfEveryId() = runTest {
        val host = Host()
        val src = Source(1)
        val push = push(host)
        host.ids = intArrayOf(1, 2)
        host.sizes[1] = 352 to 339
        host.sizes[2] = 400 to 441
        settle(host, push, src)
        host.changes = 1
        host.density = COVER_DENSITY
        push.request(intArrayOf(1), true) {}
        advanceUntilIdle()
        assertTrue(host.sent.all { it.full })
        assertEquals(listOf(1, 2), host.sent.map { it.id }.sorted())
        assertEquals(setOf(1 to (836 to 805), 2 to (950 to 1047)), host.sent.map { it.id to (it.w to it.h) }.toSet())
    }

    @Test
    fun aNewIdsFirstSendIsFull() = runTest {
        val host = Host()
        val src = Source(1)
        val push = push(host)
        settle(host, push, src)
        host.ids = intArrayOf(1, 2)
        src.state.value = src.state.value.copy(playing = false)
        advanceUntilIdle()
        assertEquals(listOf(1 to false, 2 to true), host.sent.map { it.id to it.full })
    }

    @Test
    fun beforeTheReadyGenerationTheSnapshotShowsWithThePlayingStateAndNothingIsWritten() = runTest {
        val host = Host()
        val dir = tmp.newFolder()
        val store = CoverStore(dir)
        assertTrue(store.write(CoverState(9, "Kept", "Kept Artist", false, null), 300))
        val before = File(dir, "state").readText()
        val src = Source(9, playing = true, ready = 0)
        val push = push(host, store)
        push.start(src)
        var done = false
        push.request(intArrayOf(1), true) { done = true }
        advanceUntilIdle()
        assertTrue(done)
        assertTrue(host.sent.all { it.full && it.state.track == 9L && it.state.title == "Kept" && it.state.playing })
        assertEquals(before, File(dir, "state").readText())
        assertEquals(0, src.arts)
    }

    @Test
    fun aRowThatDoesNotMatchSendsNothingToAShownIdAndTheSnapshotToANewOne() = runTest {
        val host = Host()
        val src = Source(1)
        val push = push(host)
        settle(host, push, src)
        src.rowId = 99
        var done = 0
        push.request(intArrayOf(1, 2), true) { done++ }
        advanceUntilIdle()
        assertEquals(1, done)
        assertEquals(listOf(2), host.sent.map { it.id })
        assertEquals(1L, host.sent[0].state.track)
        src.revision = 0
        src.rowId = null
        host.sent.clear()
        push.request(intArrayOf(1), true) { done++ }
        advanceUntilIdle()
        assertEquals(2, done)
        assertEquals(0, host.sent.size)
    }

    @Test
    fun nothingQueuedSendsTheEmptyState() = runTest {
        val host = Host()
        val src = Source(null)
        val push = push(host)
        push.start(src)
        advanceUntilIdle()
        assertEquals(1, host.sent.size)
        assertEquals(CoverState.NONE, host.sent[0].state)
        assertFalse(host.sent[0].play)
        src.track(2)
        advanceUntilIdle()
        assertTrue(host.sent.last().play)
    }

    @Test
    fun aThrowingHostIsLoggedAndTheNextChangeSends() = runTest {
        val host = Host()
        val src = Source(1)
        val push = push(host)
        settle(host, push, src)
        host.throws = 2
        src.track(2)
        advanceUntilIdle()
        assertEquals(0, host.sent.size)
        assertTrue(logs.contains("cover send failed"))
        src.track(3)
        advanceUntilIdle()
        assertEquals(3L, host.sent.single().state.track)
    }

    @Test
    fun aThrowingRowReadIsAMismatchSoANewIdGetsTheSnapshot() = runTest {
        val host = Host()
        val src = Source(1)
        val push = push(host)
        settle(host, push, src)
        src.rowThrows = true
        host.ids = intArrayOf(1, 2)
        src.track(2)
        advanceUntilIdle()
        assertTrue(logs.contains("cover row read failed"))
        assertEquals(listOf(2), host.sent.map { it.id })
        assertEquals(1L, host.sent[0].state.track)
    }

    @Test
    fun aThrowingArtReadSendsTheRowWithNoArt() = runTest {
        val host = Host()
        val src = Source(1)
        val push = push(host)
        settle(host, push, src)
        src.artThrows = true
        src.track(2)
        advanceUntilIdle()
        assertTrue(logs.contains("cover art read failed"))
        val s = host.sent.single().state
        assertEquals(2L, s.track)
        assertEquals("Title 2", s.title)
        assertEquals(null, s.art)
    }

    @Test
    fun aDrainCancelledInItsRowReadLogsAndSendsNothingAndRunsItsDone() = runTest {
        val host = Host()
        val src = Source(1)
        val push = push(host)
        settle(host, push, src)
        logs.clear()
        src.onPage = {
            scopes.last().cancel()
            throw CancellationException("cancelled")
        }
        var done = false
        push.request(intArrayOf(2), true) { done = true }
        advanceUntilIdle()
        assertTrue(done)
        assertEquals(emptyList<String>(), logs)
        assertEquals(0, host.sent.size)
    }

    @Test
    fun aRequestAfterAStopFollowsTheStateAgain() = runTest {
        val host = Host()
        val src = Source(1)
        val push = push(host)
        settle(host, push, src)
        push.stop()
        src.track(2)
        advanceUntilIdle()
        assertEquals(0, host.sent.size)
        push.request(intArrayOf(1), true) {}
        advanceUntilIdle()
        host.sent.clear()
        src.track(3)
        advanceUntilIdle()
        assertEquals(3L, host.sent.last().state.track)
    }

    @Test
    fun startRacingRequestMakesOneCollector() = runTest {
        val host = Host()
        val src = Source(1)
        val push = push(host)
        val go = CountDownLatch(1)
        val threads = listOf(
            thread { go.await(); push.start(src) },
            thread { go.await(); push.request(intArrayOf(1), true) {} },
            thread { go.await(); push.start(src) },
        )
        go.countDown()
        threads.forEach { it.join() }
        advanceUntilIdle()
        host.asked = 0
        src.track(2)
        advanceUntilIdle()
        assertEquals(1, host.asked)
    }

    @Test
    fun aFullSendThatThrowsIsSentOnceMoreWithoutArt() = runTest {
        val host = Host()
        val src = Source(1)
        val push = push(host)
        settle(host, push, src)
        host.throws = 1
        src.track(2)
        advanceUntilIdle()
        assertEquals(1, host.sent.size)
        assertEquals(null, host.sent[0].state.art)
        assertTrue(logs.contains("cover full send failed, again without art"))
    }

    @Test
    fun twoIdsAtTwoSizesEachGetTheirOwnLayoutAndOneDecodePerSize() = runTest {
        val host = Host()
        host.ids = intArrayOf(1, 2)
        host.sizes[1] = 836 to 805
        host.sizes[2] = 948 to 1048
        val src = Source(1)
        val push = push(host)
        push.start(src)
        advanceUntilIdle()
        assertEquals(listOf(836 to 805, 948 to 1048), host.sent.map { it.w to it.h })
        assertEquals(listOf(CoverLayout.of(836, 805).art.w, CoverLayout.of(948, 1048).art.w), host.sent.map { it.state.art!!.width })
        assertEquals(2, src.arts)
        push.request(intArrayOf(1, 2), true) {}
        advanceUntilIdle()
        assertEquals(2, src.arts)
    }

    @Test
    fun theArtIsRgb565WithinItsCapAndTransparentPixelsShowTheGround() = runTest {
        val host = Host()
        host.sizes[1] = 1440 to 3200
        val src = Source(1)
        src.cover = png(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).also { b ->
            for (y in 0 until 8) for (x in 0 until 4) b.setPixel(x, y, Tok.color_tile.toInt())
        })
        val push = push(host)
        push.start(src)
        advanceUntilIdle()
        val art = host.sent.single().state.art!!
        assertTrue(CoverLayout.of(1440, 3200).art.w > CoverPush.MAX_SIDE)
        assertEquals(489, art.width)
        assertEquals(Bitmap.Config.RGB_565, art.config)
        assertTrue(art.byteCount <= CoverPush.MAX_ART_BYTES)
        val ground = Bitmap.createBitmap(1, 1, Bitmap.Config.RGB_565).also { it.eraseColor(Tok.color_bg.toInt()) }
        assertEquals(ground.getPixel(0, 0), art.getPixel(art.width - 8, art.height / 2))
        val tile = Bitmap.createBitmap(1, 1, Bitmap.Config.RGB_565).also { it.eraseColor(Tok.color_tile.toInt()) }
        assertEquals(tile.getPixel(0, 0), art.getPixel(8, art.height / 2))
    }

    @Test
    fun theKeptBitmapSurvivesTheSnapshotAndALaterIdParcelsIt() = runTest {
        val host = Host()
        host.ids = intArrayOf(1, 2)
        val dir = tmp.newFolder()
        File(dir, "art-0.png").writeText("old")
        val src = Source(1)
        val push = push(host, CoverStore(dir))
        push.start(src)
        advanceUntilIdle()
        val art = host.sent.map { it.state.art!! }.distinct().single()
        assertFalse(art.isRecycled)
        assertTrue(File(dir, "art-1.png").isFile)
        assertFalse(File(dir, "art-0.png").exists())
        assertEquals("art-1.png", CoverStore.parse(File(dir, "state").readText())!!.art)
        host.ids = intArrayOf(1, 2, 3)
        push.request(intArrayOf(3), true) {}
        advanceUntilIdle()
        assertEquals(3, host.sent.last().id)
        assertTrue(host.sent.last().state.art === art)
    }

    @Test
    fun theArtPngIsWrittenBeforeTheState() = runTest {
        val host = Host()
        val dir = tmp.newFolder()
        val order = ArrayList<String>()
        val store = CoverStore(dir, { b, out ->
            order += if (File(dir, "state").isFile) "png after state" else "png"
            b.compress(Bitmap.CompressFormat.PNG, 0, out)
        })
        val push = push(host, store)
        push.start(Source(1))
        advanceUntilIdle()
        assertEquals(listOf("png"), order)
        assertTrue(File(dir, "state").isFile)
    }

    @Test
    fun noIdSendsNothingAndTwoStartsMakeOneCollector() = runTest {
        val host = Host()
        host.ids = intArrayOf()
        val src = Source(1)
        val push = push(host)
        push.start(src)
        push.start(src)
        advanceUntilIdle()
        assertEquals(0, host.sent.size)
        host.ids = intArrayOf(1)
        src.track(2)
        advanceUntilIdle()
        assertEquals(1, host.sent.size)
        assertEquals(2, host.asked)
    }

    @Test
    fun aRequestWithNoEngineSendsTheSnapshotNotPlayingAndRunsItsDoneAfter() = runTest {
        val host = Host()
        val store = CoverStore(tmp.newFolder())
        store.write(CoverState(9, "Kept", "Kept Artist", true, null), 300)
        val push = push(host, store)
        var sentAtDone = -1
        push.request(intArrayOf(1, 2), true) { sentAtDone = host.sent.size }
        advanceUntilIdle()
        assertEquals(2, sentAtDone)
        assertTrue(host.sent.all { it.full && it.state.track == 9L && !it.state.playing })
    }

    @Test
    fun nothingStartsBelowApi31OrWithNoWidgetManager() {
        val app = RuntimeEnvironment.getApplication()
        assertFalse(CoverPush.starts(app, Build.VERSION_CODES.R) { AppWidgetManager.getInstance(it) })
        assertFalse(CoverPush.starts(app, Build.VERSION_CODES.S) { null })
        assertTrue(CoverPush.starts(app, Build.VERSION_CODES.S) { AppWidgetManager.getInstance(it) })
    }

    private companion object {
        const val COVER_DENSITY = 2.375f
    }
}
