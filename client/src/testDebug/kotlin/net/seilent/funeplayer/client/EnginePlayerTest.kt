package net.seilent.funeplayer.client

import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.seilent.funekit.api.EngineEvent
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.Repeat
import net.seilent.funekit.api.engine.Dac
import net.seilent.funekit.api.engine.Output
import net.seilent.funeplayer.engine.EnginePlayer
import net.seilent.funeplayer.engine.Native
import net.seilent.funeplayer.engine.NativeEvent
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EnginePlayerTest {
    private class Tap(private val inner: Native) : Native by inner {
        val posted = CopyOnWriteArrayList<Call>()

        @Volatile
        var clip = false

        @Volatile
        var ahead = false

        lateinit var sink: (NativeEvent) -> Unit

        override fun listen(sink: (NativeEvent) -> Unit) {
            this.sink = sink
            inner.listen(sink)
        }

        override fun post(id: Long, call: Call) {
            posted += call
            inner.post(id, call)
        }

        override fun query(generation: Long, query: Query): Answer {
            val a = inner.query(generation, query)
            if (query !is Query.Rows || query.listing != Listing.Queue || a !is Answer.Paged) return a
            if (ahead) {
                ahead = false
                return Answer.Paged(a.page?.let { it.copy(revision = it.revision + 1) })
            }
            if (!clip) return a
            return Answer.Paged(a.page?.let { it.copy(rows = it.rows.take(1)) })
        }
    }

    private class Bench(
        val side: Side,
        val tap: Tap,
        val cold: ColdNative?,
        val player: EnginePlayer,
        val cleared: MutableList<Boolean>,
        val reasons: MutableList<Int>,
        val items: MutableList<String?>,
    )

    private fun TestScope.bench(cold: Boolean = false, main: TestCoroutineScheduler? = null, io: TestCoroutineScheduler? = null): Bench {
        val taps = mutableListOf<Tap>()
        val colds = mutableListOf<ColdNative>()
        val side = startPlayer(FakeSet.Main, 1) { n -> Tap(if (cold) ColdNative(n).also { colds += it } else n).also { taps += it } }
        val run = StandardTestDispatcher(testScheduler)
        val cleared = mutableListOf<Boolean>()
        val player = EnginePlayer(
            app,
            Looper.getMainLooper(),
            side.engine,
            main?.let { StandardTestDispatcher(it) } ?: run,
            io?.let { StandardTestDispatcher(it) } ?: run,
        ) { cleared += side.fake.player.state.value.playing }
        val reasons = mutableListOf<Int>()
        val items = mutableListOf<String?>()
        player.addListener(
            object : Player.Listener {
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    reasons += reason
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    items += mediaItem?.mediaId
                }
            },
        )
        runCurrent()
        io?.let { read(it) }
        return Bench(side, taps.single(), colds.singleOrNull(), player, cleared, reasons, items)
    }

    private fun TestScope.read(io: TestCoroutineScheduler) {
        io.runCurrent()
        runCurrent()
    }

    private suspend fun TestScope.play(b: Bench, index: Int = 0, posMs: Long = 0): List<Long> {
        val ids = b.side.fake.library.view().page(Listing.Songs, 0, SONGS).rows.map { it.id }
        b.side.fake.player.play(ids, index, posMs)
        runCurrent()
        return ids
    }

    private fun Bench.playing() = side.fake.player.state.value.playing

    private fun TestScope.noisy() {
        app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
    }

    private fun focus() = shadowOf(app.getSystemService(AudioManager::class.java)).lastAudioFocusRequest

    private fun TestScope.change(focusChange: Int) {
        focus().listener.onAudioFocusChange(focusChange)
        runCurrent()
    }

    private suspend fun TestScope.usb(b: Bench, on: Boolean) {
        val sound = b.side.fake.settings.sound.value
        b.side.fake.settings.update(sound.copy(output = if (on) Output.Usb else Output.System))
        runCurrent()
    }

    @Test
    fun theSessionCommandsMapToTheEngine() = runTest {
        val b = bench()
        val ids = play(b)
        val p = b.player
        val st = b.side.fake.player.state
        assertTrue(p.isPlaying)
        assertEquals(ids[0].toString(), p.currentMediaItem?.mediaId)

        p.pause()
        runCurrent()
        assertFalse(st.value.playing)
        assertFalse(p.isPlaying)
        p.play()
        runCurrent()
        assertTrue(st.value.playing)

        p.seekToNext()
        runCurrent()
        assertEquals(1, st.value.index)
        assertEquals(ids[1].toString(), p.currentMediaItem?.mediaId)
        p.seekToPrevious()
        runCurrent()
        assertEquals(0, st.value.index)
        p.seekTo(SEEK_MS)
        runCurrent()
        assertEquals(SEEK_MS, st.value.anchor.ms(b.side.engine.clock()))

        p.repeatMode = Player.REPEAT_MODE_ALL
        runCurrent()
        assertEquals(Repeat.All, st.value.repeat)
        p.shuffleModeEnabled = true
        runCurrent()
        assertTrue(st.value.shuffle)
        p.release()
    }

    @Test
    fun previousWrapsAtTheFirstItemOnRepeatAllAndRestartsTheItemPastThreeSeconds() = runTest {
        val b = bench()
        play(b)
        val p = b.player
        val st = b.side.fake.player.state
        p.repeatMode = Player.REPEAT_MODE_ALL
        runCurrent()
        p.seekToPrevious()
        runCurrent()
        assertEquals(Call.Prev, b.tap.posted.last())
        assertEquals(SONGS - 1, st.value.index)

        p.seekToNext()
        runCurrent()
        assertEquals(0, st.value.index)
        p.seekToNext()
        runCurrent()
        assertEquals(1, st.value.index)
        p.seekTo(PAST_MS)
        runCurrent()
        p.seekToPrevious()
        runCurrent()
        assertEquals(Call.Prev, b.tap.posted.last())
        assertEquals(1, st.value.index)
        assertEquals(0L, st.value.anchor.ms(b.side.engine.clock()))
        p.release()
    }

    @Test
    fun aPreviousAfterTheQueueEndPlaysTheRowBefore() = runTest {
        val b = bench()
        val last = b.side.fake.library.view().page(Listing.Songs, 0, SONGS).rows[SONGS - 1]
        play(b, SONGS - 1, checkNotNull(last.durationMs) - RUN_MS)
        advanceTimeBy(RUN_MS * 2)
        runCurrent()
        assertFalse(b.playing())
        b.player.seekToPrevious()
        runCurrent()
        assertEquals(Call.Prev, b.tap.posted.last())
        assertEquals(SONGS - 2, b.side.fake.player.state.value.index)
        assertTrue(b.playing())
        b.player.release()
    }

    @Test
    fun aPausedSeekToTheEndOfTheLastRowIsReady() = runTest {
        val b = bench()
        val last = b.side.fake.library.view().page(Listing.Songs, 0, SONGS).rows[SONGS - 1]
        play(b, SONGS - 1)
        b.player.pause()
        runCurrent()
        b.player.seekTo(checkNotNull(last.durationMs))
        runCurrent()
        assertEquals(Player.STATE_READY, b.player.playbackState)
        assertFalse(b.player.playWhenReady)
        assertEquals(checkNotNull(last.durationMs), b.player.currentPosition)
        b.player.release()
    }

    @Test
    fun aWindowWhoseQueueRowsMissTheCurrentTrackIsEmpty() = runTest {
        val b = bench()
        play(b, 1)
        val p = b.player
        assertEquals(SONGS, p.mediaItemCount)
        b.tap.clip = true
        p.seekToNext()
        runCurrent()
        assertEquals(2, b.side.fake.player.state.value.index)
        assertEquals(0, p.mediaItemCount)
        assertEquals(Player.STATE_IDLE, p.playbackState)

        b.tap.clip = false
        b.side.fake.player.prev()
        runCurrent()
        assertEquals(SONGS, p.mediaItemCount)
        assertEquals(1, p.currentMediaItemIndex)
        p.release()
    }

    @Test
    fun theCurrentItemCarriesTheQueueRowMetadataAndArt() = runTest {
        val b = bench()
        val song = trackOf(b.side.fake, "Slow Comet")
        b.side.fake.player.play(listOf(song), 0, 0)
        runCurrent()
        val row = b.side.fake.library.view().page(Listing.Queue, 0, 1).rows.single()
        val m = b.player.mediaMetadata
        assertEquals(row.title, m.title.toString())
        assertEquals(row.sub, m.artist.toString())
        assertEquals(row.album, m.albumTitle.toString())
        assertEquals(row.durationMs, m.durationMs)
        assertEquals(ART_SIDE, b.side.native.artSide)
        assertEquals(ART_PX, pngSide(checkNotNull(m.artworkData)))
        b.player.release()
    }

    @Test
    fun aReadyGenerationReadsTheWindowAgain() = runTest {
        val b = bench(cold = true)
        val song = trackOf(b.side.fake, "Slow Comet")
        b.side.fake.player.play(listOf(song), 0, 0)
        runCurrent()
        assertEquals(0L, b.side.engine.ready.value)
        assertEquals("", b.player.mediaMetadata.title?.toString().orEmpty())
        checkNotNull(b.cold).load()
        runCurrent()
        val row = b.side.fake.library.view().page(Listing.Queue, 0, 1).rows.single()
        assertEquals(b.side.engine.generation, b.side.engine.ready.value)
        assertEquals(row.title, b.player.mediaMetadata.title.toString())
        b.player.release()
    }

    @Test
    fun aSkipShowsTheItemItLandsOnOnce() = runTest {
        val io = TestCoroutineScheduler()
        val b = bench(io = io)
        val ids = play(b, 1)
        b.side.fake.player.pause()
        runCurrent()
        read(io)
        val p = b.player
        assertEquals(ids[1].toString(), b.items.lastOrNull())
        b.items.clear()
        p.seekToPrevious()
        runCurrent()
        assertEquals(listOf(ids[0].toString()), b.items)
        assertEquals(ids[0].toString(), p.currentMediaItem?.mediaId)
        read(io)
        assertEquals(listOf(ids[0].toString()), b.items)
        p.seekToNext()
        runCurrent()
        assertEquals(listOf(ids[0].toString(), ids[1].toString()), b.items)
        read(io)
        assertEquals(listOf(ids[0].toString(), ids[1].toString()), b.items)
        p.release()
    }

    @Test
    fun twoNextsWithTheReadHeldBothReachTheCore() = runTest {
        val io = TestCoroutineScheduler()
        val b = bench(io = io)
        val ids = play(b)
        b.side.fake.player.pause()
        runCurrent()
        read(io)
        val p = b.player
        assertEquals(ids[0].toString(), b.items.lastOrNull())
        p.seekToNext()
        runCurrent()
        p.seekToNext()
        runCurrent()
        assertEquals(listOf(Call.Next, Call.Next), b.tap.posted.filter { it == Call.Next })
        assertEquals(2, b.side.fake.player.state.value.index)
        p.release()
    }

    @Test
    fun aReadThatLandsAfterTheStateMovedShowsItsOwnKeysState() = runTest {
        val main = TestCoroutineScheduler()
        val io = TestCoroutineScheduler()
        val b = bench(main = main, io = io)
        val ids = play(b, 1)
        main.runCurrent()
        io.runCurrent()
        main.runCurrent()
        val p = b.player
        assertEquals(ids[1].toString(), b.items.lastOrNull())
        val fake = b.side.fake.player
        fake.play(ids, 0, ANEW_MS)
        runCurrent()
        main.runCurrent()
        fake.pause()
        runCurrent()
        main.runCurrent()
        io.runCurrent()
        fake.playAt(2, fake.state.value.queueRevision)
        runCurrent()
        main.runCurrent()
        assertEquals(ids[0].toString(), p.currentMediaItem?.mediaId)
        assertFalse(p.playWhenReady)
        assertEquals(ANEW_MS, p.currentPosition)
        io.runCurrent()
        main.runCurrent()
        assertEquals(ids[2].toString(), p.currentMediaItem?.mediaId)
        assertTrue(p.isPlaying)
        p.release()
    }

    @Test
    fun aStateDuringAHeldReadsJoinReachesTheNextKeysWindow() = runTest {
        val main = TestCoroutineScheduler()
        val io = TestCoroutineScheduler()
        val b = bench(main = main, io = io)
        val ids = play(b, 1)
        main.runCurrent()
        io.runCurrent()
        main.runCurrent()
        val p = b.player
        assertEquals(ids[1].toString(), b.items.lastOrNull())
        val fake = b.side.fake.player
        fake.next()
        runCurrent()
        main.runCurrent()
        fake.play(ids, 0, ANEW_MS)
        runCurrent()
        main.runCurrent()
        fake.pause()
        runCurrent()
        main.runCurrent()
        io.runCurrent()
        main.runCurrent()
        io.runCurrent()
        fake.playAt(2, fake.state.value.queueRevision)
        runCurrent()
        main.runCurrent()
        assertEquals(ids[0].toString(), p.currentMediaItem?.mediaId)
        assertFalse(p.playWhenReady)
        assertEquals(ANEW_MS, p.currentPosition)
        p.release()
    }

    @Test
    fun aSkipOnRepeatAllShowsOnlyTheRowItLandsOn() = runTest {
        val io = TestCoroutineScheduler()
        val b = bench(io = io)
        val ids = play(b)
        b.side.fake.player.repeat(Repeat.All)
        runCurrent()
        read(io)
        val p = b.player
        assertEquals(ids[0].toString(), b.items.lastOrNull())
        assertEquals(Player.REPEAT_MODE_ALL, p.repeatMode)
        b.items.clear()
        p.seekToPrevious()
        runCurrent()
        assertEquals(emptyList<String?>(), b.items)
        read(io)
        assertEquals(listOf(ids[2].toString()), b.items)
        b.items.clear()
        p.seekToNext()
        runCurrent()
        assertEquals(emptyList<String?>(), b.items)
        read(io)
        assertEquals(listOf(ids[0].toString()), b.items)
        p.release()
    }

    @Test
    fun aMoveFromAClientShowsTheRowItLandsOnAtOnce() = runTest {
        val io = TestCoroutineScheduler()
        val b = bench(io = io)
        val ids = play(b, 1, FROM_MS)
        read(io)
        b.side.fake.player.pause()
        runCurrent()
        val p = b.player
        assertEquals(ids[1].toString(), b.items.lastOrNull())
        b.side.fake.player.prev()
        runCurrent()
        assertEquals(ids[0].toString(), p.currentMediaItem?.mediaId)
        assertEquals(0L, p.currentPosition)
        assertFalse(p.playWhenReady)
        p.release()
    }

    @Test
    fun aMoveOutsideTheWindowHoldsTheOldItemAtItsOwnPosition() = runTest {
        val io = TestCoroutineScheduler()
        val b = bench(io = io)
        val ids = play(b, 0, FROM_MS)
        read(io)
        val fake = b.side.fake.player
        fake.pause()
        runCurrent()
        val p = b.player
        assertEquals(ids[0].toString(), b.items.lastOrNull())
        val held = fake.state.value.anchor.ms(b.side.engine.clock())
        fake.playAt(2, fake.state.value.queueRevision)
        runCurrent()
        assertEquals(ids[0].toString(), p.currentMediaItem?.mediaId)
        assertFalse(p.playWhenReady)
        assertEquals(held, p.currentPosition)
        read(io)
        assertEquals(ids[2].toString(), p.currentMediaItem?.mediaId)
        assertTrue(p.isPlaying)
        p.release()
    }

    @Test
    fun aPageAtAnotherRevisionKeepsTheWindowItHas() = runTest {
        val b = bench()
        val ids = play(b, 1)
        val p = b.player
        assertEquals(ids[1].toString(), b.items.lastOrNull())
        b.tap.ahead = true
        b.side.fake.player.next()
        runCurrent()
        assertEquals(Player.STATE_READY, p.playbackState)
        assertEquals(SONGS, p.mediaItemCount)
        assertEquals(ids[2].toString(), p.currentMediaItem?.mediaId)
        p.release()
    }

    @Test
    fun aTransientFocusLossPausesKeepsThePreferenceAndTheGainResumes() = runTest {
        val b = bench()
        play(b)
        change(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(b.playing())
        change(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(b.playing())
        assertEquals(emptyList<Boolean>(), b.cleared)
        b.player.release()
    }

    @Test
    fun aControllerPauseDuringATransientLossHoldsAtTheGain() = runTest {
        val b = bench()
        val p = b.player
        play(b)
        change(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(b.playing())
        assertTrue(p.playWhenReady)
        assertEquals(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS, p.playbackSuppressionReason)
        assertFalse(p.isPlaying)
        p.pause()
        runCurrent()
        assertFalse(p.playWhenReady)
        assertEquals(Player.PLAYBACK_SUPPRESSION_REASON_NONE, p.playbackSuppressionReason)
        change(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(b.playing())
        p.release()
    }

    @Test
    fun aClientPauseDuringATransientLossHoldsAtTheGain() = runTest {
        val b = bench()
        val rig = connect(b.side)
        play(b)
        change(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(b.playing())
        assertTrue(b.player.playWhenReady)
        rig.client.player.pause()
        runCurrent()
        assertFalse(b.player.playWhenReady)
        change(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(b.playing())
        b.player.release()
    }

    @Test
    fun aSleepTimerFiringDuringATransientLossAbandonsFocusAndTheGainResumesNothing() = runTest {
        val b = bench()
        val audio = shadowOf(app.getSystemService(AudioManager::class.java))
        play(b)
        val asked = focus()
        change(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(b.playing())
        assertTrue("premise: the loss holds play when ready", b.player.playWhenReady)
        assertEquals(Reply.Done, b.side.engine.call(Call.Sleep(1)))
        advanceTimeBy(SLEEP_MS + 1)
        runCurrent()
        assertEquals("premise: the loss and the timer each paused", 2, b.tap.posted.count { it == Call.Pause })
        assertFalse(b.player.playWhenReady)
        assertEquals(asked.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
        change(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(b.playing())
        assertFalse(Call.Resume in b.tap.posted)
        b.player.release()
    }

    @Test
    fun aPermanentFocusLossPausesThenClearsThePreference() = runTest {
        val b = bench()
        play(b)
        val listener = focus().listener
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        runCurrent()
        assertFalse(b.playing())
        assertEquals(listOf(false), b.cleared)
        assertEquals(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS, b.reasons.last())
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        runCurrent()
        assertFalse(b.playing())
        b.player.release()
    }

    @Test
    fun aDeniedFocusRequestPauses() = runTest {
        val b = bench()
        shadowOf(app.getSystemService(AudioManager::class.java)).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        play(b)
        assertFalse(b.playing())
        b.player.release()
    }

    @Test
    fun aRefusedRequestOnARerouteIsALoss() = runTest {
        val b = bench()
        play(b)
        shadowOf(app.getSystemService(AudioManager::class.java)).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        usb(b, true)
        assertFalse(b.playing())
        assertEquals(listOf(false), b.cleared)
        b.player.release()
    }

    @Test
    fun aDuckGoesThroughTheEngineOnTheUsbRouteAndHoldsToTheGain() = runTest {
        val b = bench()
        play(b)
        assertFalse(focus().audioFocusRequest.willPauseWhenDucked())
        change(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertFalse(b.side.native.ducked)
        assertTrue(b.playing())
        change(AudioManager.AUDIOFOCUS_GAIN)

        usb(b, true)
        assertTrue(focus().audioFocusRequest.willPauseWhenDucked())
        change(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertTrue(b.side.native.ducked)
        assertTrue(b.playing())
        usb(b, false)
        assertTrue(b.side.native.ducked)
        change(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(b.side.native.ducked)
        b.player.release()
    }

    @Test
    fun noisyPausesWithItsReasonExceptOnTheUsbRoute() = runTest {
        val b = bench()
        play(b)
        usb(b, true)
        noisy()
        assertTrue(b.playing())
        usb(b, false)
        noisy()
        assertFalse(b.playing())
        assertEquals(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY, b.reasons.last())
        b.player.release()
    }

    @Test
    fun theQueueEndReadsTheLastItemPausedAtItsStart() = runTest {
        val b = bench()
        val last = b.side.fake.library.view().page(Listing.Songs, 0, SONGS).rows[SONGS - 1]
        play(b, SONGS - 1, checkNotNull(last.durationMs) - RUN_MS)
        assertEquals(Player.STATE_READY, b.player.playbackState)
        advanceTimeBy(RUN_MS * 2)
        runCurrent()
        assertFalse(b.playing())
        assertEquals(Player.STATE_READY, b.player.playbackState)
        assertFalse(b.player.playWhenReady)
        assertEquals(Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM, b.reasons.last())
        assertEquals(last.id.toString(), b.player.currentMediaItem?.mediaId)
        assertEquals(0L, b.player.currentPosition)
        b.player.release()
    }

    @Test
    fun aSeekAtTheQueueEndIsNotOfferedAndAPlayThenAStopOfferIt() = runTest {
        val b = bench()
        val p = b.player
        val last = b.side.fake.library.view().page(Listing.Songs, 0, SONGS).rows[SONGS - 1]
        play(b, SONGS - 1, checkNotNull(last.durationMs) - RUN_MS)
        assertTrue(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        advanceTimeBy(RUN_MS * 2)
        runCurrent()
        assertFalse(b.playing())
        assertEquals(last.id, b.side.engine.ended.value)
        assertFalse(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        val sent = b.tap.posted.size
        p.seekTo(SEEK_MS)
        assertEquals(Player.STATE_READY, p.playbackState)
        runCurrent()
        assertEquals(sent, b.tap.posted.size)
        assertEquals(0L, p.currentPosition)
        p.play()
        runCurrent()
        assertTrue(b.playing())
        assertNull(b.side.engine.ended.value)
        assertTrue(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        p.stop()
        runCurrent()
        val st = b.side.fake.player.state.value
        assertFalse(st.playing)
        assertEquals(0L, st.anchor.frame)
        assertEquals(SONGS - 1, st.index)
        assertTrue(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        p.release()
    }

    @Test
    fun aTransientLossThatMeetsTheQueueEndHoldsItAtTheGain() = runTest {
        val main = TestCoroutineScheduler()
        val b = bench(main = main)
        val p = b.player
        val audio = shadowOf(app.getSystemService(AudioManager::class.java))
        val last = b.side.fake.library.view().page(Listing.Songs, 0, SONGS).rows[SONGS - 1]
        play(b, SONGS - 1, checkNotNull(last.durationMs) - RUN_MS)
        main.runCurrent()
        runCurrent()
        main.runCurrent()
        val asked = focus()
        asked.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        advanceTimeBy(RUN_MS * 2)
        runCurrent()
        main.runCurrent()
        runCurrent()
        main.runCurrent()
        assertFalse(p.playWhenReady)
        assertEquals(Player.PLAYBACK_SUPPRESSION_REASON_NONE, p.playbackSuppressionReason)
        assertEquals(asked.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
        asked.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        main.runCurrent()
        runCurrent()
        assertFalse(b.playing())
        assertFalse(Call.Resume in b.tap.posted)
        p.release()
    }

    @Test
    fun aStateOffTheQueueEndShapeBeforeAnEndedKeepsTheSeekOffered() = runTest {
        val b = bench()
        val p = b.player
        val rows = b.side.fake.library.view().page(Listing.Songs, 0, SONGS).rows
        play(b, SONGS - 1, checkNotNull(rows[SONGS - 1].durationMs) - RUN_MS)
        val s = b.side.engine.state.value
        val t = checkNotNull(s.track)
        val e0 = s.copy(playing = false, anchor = s.anchor.copy(frame = 0, running = false))
        val ended = { v: PlayerState ->
            b.tap.sink(NativeEvent.State(v))
            b.tap.sink(NativeEvent.Event(EngineEvent.Ended(t)))
            runCurrent()
            b.side.engine.ended.value
        }
        assertNull(ended(e0.copy(playing = true, anchor = e0.anchor.copy(running = true))))
        assertTrue(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        assertNull(ended(e0.copy(track = rows[0].id)))
        assertTrue(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        assertNull(ended(e0.copy(repeat = Repeat.One)))
        assertTrue(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        assertNull(ended(e0.copy(index = SONGS - 2)))
        assertTrue(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        assertNull(ended(e0.copy(anchor = e0.anchor.copy(frame = FRAME_OFF))))
        assertTrue(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        advanceTimeBy(RUN_MS * 2)
        runCurrent()
        assertEquals(t, b.side.engine.ended.value)
        assertFalse(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        val end = b.side.engine.state.value
        b.tap.sink(NativeEvent.State(end.copy(anchor = end.anchor.copy(frame = FRAME_OFF))))
        runCurrent()
        assertNull(b.side.engine.ended.value)
        assertTrue(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        p.release()
    }

    @Test
    fun anAddAtTheQueueEndOffersTheSeekAgain() = runTest {
        val b = bench()
        val p = b.player
        val rows = b.side.fake.library.view().page(Listing.Songs, 0, SONGS).rows
        val first = rows[0].id
        play(b, SONGS - 1, checkNotNull(rows[SONGS - 1].durationMs) - RUN_MS)
        advanceTimeBy(RUN_MS * 2)
        runCurrent()
        assertFalse(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        assertEquals(1, b.side.fake.player.enqueue(listOf(first)))
        runCurrent()
        assertNull(b.side.engine.ended.value)
        assertTrue(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        assertEquals(first.toString(), p.currentMediaItem?.mediaId)
        assertFalse(p.playWhenReady)
        assertEquals(0L, p.currentPosition)
        p.release()
    }

    @Test
    fun thePositionRunsWhilePlayingAndFreezesOnPause() = runTest {
        val b = bench()
        play(b)
        advanceTimeBy(RUN_MS)
        assertEquals(RUN_MS, b.player.currentPosition)
        b.player.pause()
        runCurrent()
        val held = b.player.currentPosition
        assertEquals(RUN_MS, held)
        advanceTimeBy(RUN_MS)
        assertEquals(held, b.player.currentPosition)
        b.player.release()
    }

    @Test
    fun theUsbRouteIsARemoteDeviceInFuneOsDetentsAtTheLevelOfItsDac() = runTest {
        val b = bench()
        val p = b.player
        play(b)
        assertEquals(DeviceInfo.PLAYBACK_TYPE_LOCAL, p.deviceInfo.playbackType)
        assertFalse(p.isCommandAvailable(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS))

        usb(b, true)
        val sound = b.side.fake.settings.sound
        assertEquals(DeviceInfo.PLAYBACK_TYPE_REMOTE, p.deviceInfo.playbackType)
        assertEquals(DETENTS, p.deviceInfo.maxVolume)
        assertEquals(SAFE_DETENT, p.deviceVolume)
        p.setDeviceVolume(LEVEL_DETENT, 0)
        runCurrent()
        assertEquals(LEVEL_INDEX, sound.value.volume)
        assertEquals(LEVEL_DETENT, p.deviceVolume)
        p.increaseDeviceVolume(0)
        runCurrent()
        assertEquals(UP_INDEX, sound.value.volume)
        assertEquals(LEVEL_DETENT + 1, p.deviceVolume)
        p.decreaseDeviceVolume(0)
        runCurrent()
        assertEquals(LEVEL_INDEX, sound.value.volume)
        assertEquals(LEVEL_DETENT, p.deviceVolume)
        assertEquals(listOf(Call.SetVolumePercent(LEVEL_DETENT * STEP_PCT), Call.StepVolume(1), Call.StepVolume(-1)), b.tap.posted.takeLast(3))

        b.side.native.attachDac(Dac(1, 2, "other"))
        runCurrent()
        assertEquals(SAFE_DETENT, p.deviceVolume)
        usb(b, false)
        assertEquals(DeviceInfo.PLAYBACK_TYPE_LOCAL, p.deviceInfo.playbackType)
        p.release()
    }

    @Test
    fun resumptionOffersTheQueueAtItsPositionAndNothingWhenEmpty() = runTest {
        val b = bench()
        val empty = b.player.resumption()
        runCurrent()
        assertTrue(runCatching { empty.get() }.exceptionOrNull() is ExecutionException)

        val ids = play(b, 1, RESUME_MS)
        b.player.pause()
        runCurrent()
        val offer = b.player.resumption()
        runCurrent()
        val r = offer.get()
        assertEquals(ids.map { it.toString() }, r.mediaItems.map { it.mediaId })
        assertEquals(1, r.startIndex)
        assertEquals(RESUME_MS, r.startPositionMs)
        b.player.release()
    }

    @Test
    fun theRecentRootOffersTheCurrentItemOnly() = runTest {
        val b = bench()
        val empty = b.player.recent(null)
        runCurrent()
        assertEquals(emptyList<String>(), empty.get().value?.map { it.mediaId })

        val ids = play(b, 1)
        val recent = b.player.recent(null)
        runCurrent()
        val items = checkNotNull(recent.get().value)
        assertEquals(listOf(ids[1].toString()), items.map { it.mediaId })
        assertEquals(true, items.single().mediaMetadata.isPlayable)
        b.player.release()
    }

    private companion object {
        const val SONGS = 3
        const val SEEK_MS = 5_000L
        const val RUN_MS = 2_000L
        const val RESUME_MS = 30_000L
        const val PAST_MS = 4_000L
        const val FRAME_OFF = 4_410L
        const val FROM_MS = 1_000L
        const val ANEW_MS = 5_000L
        const val ART_PX = 8
        const val ART_SIDE = 320
        const val STEP_PCT = 5
        const val DETENTS = 20
        const val SAFE_DETENT = 9
        const val LEVEL_DETENT = 10
        const val LEVEL_INDEX = 205
        const val UP_INDEX = 210
        const val SLEEP_MS = 60_000L
    }
}
