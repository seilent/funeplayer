package net.seilent.funeplayer.launcher.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.api.Disconnected
import net.seilent.funekit.api.Lyrics
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi", application = LyricsApp::class)
class LyricsOffsetTest : LyricsRig() {
    private class Held(private val inner: Lyrics) : Lyrics by inner {
        val sets = mutableListOf<Int>()
        val tracks = mutableListOf<Long>()
        var hold: CompletableDeferred<Unit>? = null
        var fail = false

        override suspend fun setOffset(track: Long, ms: Int) {
            sets += ms
            tracks += track
            hold?.await()
            if (fail) throw Disconnected()
            inner.setOffset(track, ms)
        }
    }

    private val held by lazy { Held(fake.lyrics) }

    override val lyrics: Lyrics get() = held

    private fun at(ms: Int, titles: List<String> = listOf("Slow Comet")) {
        runBlocking { fake.lyrics.setOffset(id(titles.first()), ms) }
        compose()
        npOn(*titles.toTypedArray())
        until("premise: the stored mode opens lyrics") { shown() }
        sheetUp()
    }

    private fun storedMs(): Int = runBlocking { fake.lyrics.offsetMs(id("Slow Comet")) }

    private fun holdAt(x: Float, y: Float) {
        sync()
        val d = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, x, y, d)
        frames(HOLD_MS)
        send(MotionEvent.ACTION_UP, x, y, d)
        settle()
    }

    private fun holdRow() = holdAt(page.widthPx / 2f, rowY())

    private fun shot(): Bitmap {
        apply()
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        return b
    }

    private fun holdNumber() {
        shot()
        holdAt(px(Tok.edge, page.stdPpu) + 2f, px(page.board.overlayRingY, page.stdPpu) - 2f)
    }

    private fun field() = rule.onNode(hasSetTextAction())

    private fun fieldText(): String = field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun type(t: String) {
        field().performTextReplacement(t)
        settle()
    }

    private fun done() {
        field().performImeAction()
        settle()
    }

    @Test
    fun theSheetShowsTheStoredOffset() {
        at(STORED)
        assertEquals("+250 MS", offsetShown())
    }

    @Test
    fun aStepAndKeepStoresTheOffset() {
        at(STORED)
        assertEquals("premise: the lines are read at the stored offset", listOf(11_750L, 18_250L, 24_750L), lines())
        hudUp()
        plus()
        assertEquals("+350 MS", offsetShown())
        assertEquals("the lines retime with the step", listOf(11_650L, 18_150L, 24_650L), lines())
        exit()
        assertEquals(listOf(350), held.sets)
        assertEquals(350, storedMs())
        assertEquals("the sheet stays", OverKind.Sheet, stack.overlay?.kind)
    }

    @Test
    fun aBackWhileEditingRestoresAndStoresNothing() {
        at(STORED)
        hudUp()
        plus()
        assertEquals("premise: the step shows", "+350 MS", offsetShown())
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertEquals("+250 MS", offsetShown())
        assertEquals(listOf(11_750L, 18_250L, 24_750L), lines())
        assertEquals("nothing stored", emptyList<Int>(), held.sets)
        assertEquals(STORED, storedMs())
    }

    @Test
    fun aVolumeKeyOnTheHudStepsAThousand() {
        at(STORED)
        hudUp()
        press(KeyEvent.KEYCODE_VOLUME_UP)
        settle()
        assertEquals("+1250 MS", offsetShown())
        press(KeyEvent.KEYCODE_VOLUME_DOWN)
        press(KeyEvent.KEYCODE_VOLUME_DOWN)
        settle()
        assertEquals("-750 MS", offsetShown())
    }

    @Test
    fun theOffsetStopsAt60000() {
        at(NEAR_MAX)
        hudUp()
        press(KeyEvent.KEYCODE_VOLUME_UP)
        settle()
        assertEquals("+60000 MS", offsetShown())
        press(KeyEvent.KEYCODE_VOLUME_UP)
        settle()
        assertEquals("+60000 MS", offsetShown())
        exit()
        assertEquals(listOf(MAX_MS), held.sets)
    }

    @Test
    fun aHoldOnOffsetOpensTheEntryAndDoneStoresIt() {
        at(STORED)
        holdRow()
        assertEquals("the hold opens the typed entry", OverKind.Keyboard, stack.overlay?.kind)
        assertEquals("the field holds the shown offset", STORED.toString(), fieldText())
        type(TYPED.toString())
        done()
        assertEquals(listOf(TYPED), held.sets)
        assertEquals(TYPED, storedMs())
        until("the lyrics sheet returns") { stack.overlay?.kind == OverKind.Sheet && stack.phase == Phase.Rest }
        settle()
        assertEquals("-500 MS", offsetShown())
    }

    @Test
    fun aDoneWithTheStartValueStoresNothing() {
        at(STORED)
        holdRow()
        assertEquals("premise: the typed entry is up", OverKind.Keyboard, stack.overlay?.kind)
        done()
        assertEquals("a done on the start value stores nothing", emptyList<Int>(), held.sets)
        assertEquals(STORED, storedMs())
    }

    @Test
    fun aHeldHudNumberReturnsToTheSheetAndItsHud() {
        at(STORED)
        hudUp()
        holdNumber()
        assertEquals("the held number opens the typed entry", OverKind.Keyboard, stack.overlay?.kind)
        type(TYPED.toString())
        done()
        assertEquals(listOf(TYPED), held.sets)
        until("the lyrics sheet returns") { stack.overlay?.kind == OverKind.Sheet && stack.phase == Phase.Rest }
        settle()
        assertEquals("-500 MS", offsetShown())
        plus()
        assertEquals("its hud is up again and steps the typed value", "-400 MS", offsetShown())
        assertEquals("the offset is in edit again", 0, menu.edit)
    }

    @Test
    fun aDoneAfterATrackChangeStoresOnTheOpenedTrackAndReopensNothing() {
        at(STORED, listOf("Slow Comet", "Umbrella"))
        holdRow()
        assertEquals("premise: the typed entry is up", OverKind.Keyboard, stack.overlay?.kind)
        runBlocking { fake.player.next() }
        settle()
        type(TYPED.toString())
        done()
        assertEquals("the offset goes to the track the entry opened for", listOf(id("Slow Comet")), held.tracks)
        assertEquals(listOf(TYPED), held.sets)
        assertNull("no sheet reopens over another track's lyrics", stack.overlay)
    }

    @Test
    fun twoKeepsStoreTheLastKeptValue() {
        at(STORED)
        held.hold = CompletableDeferred()
        hudUp()
        plus()
        exit()
        assertEquals("premise: the first keep is in flight", listOf(350), held.sets)
        hudUp()
        plus()
        exit()
        hudUp()
        plus()
        exit()
        assertEquals("+550 MS", offsetShown())
        held.hold?.complete(Unit)
        settle()
        assertEquals("the one in flight, then the last kept", listOf(350, 550), held.sets)
        assertEquals(550, storedMs())
    }

    @Test
    fun aKeepDuringAPlayerRestartLogsAndTheNextReadShowsTheStored() {
        at(STORED, listOf("Slow Comet", "Umbrella"))
        held.fail = true
        hudUp()
        plus()
        exit()
        assertEquals(listOf(350), held.sets)
        assertTrue(
            "the lost write logs",
            ShadowLog.getLogsForTag(TAG).any { it.msg == "lyrics offset: player disconnected" },
        )
        runBlocking { fake.player.next() }
        settle()
        read("Umbrella")
        runBlocking { fake.player.play(listOf(id("Slow Comet")), 0, 0) }
        settle()
        read("Slow Comet")
        assertEquals("the next read shows the stored offset", STORED, model.lyrics.offsetMs)
        assertEquals(listOf(11_750L, 18_250L, 24_750L), lines())
    }

    @Test
    fun aKeepAfterALostWriteStoresTheSameValueAgain() {
        at(STORED, listOf("Slow Comet", "Umbrella"))
        held.fail = true
        hudUp()
        plus()
        exit()
        assertEquals("premise: the first keep is lost", listOf(350), held.sets)
        held.fail = false
        runBlocking { fake.player.next() }
        settle()
        read("Umbrella")
        runBlocking { fake.player.play(listOf(id("Slow Comet")), 0, 0) }
        settle()
        read("Slow Comet")
        until("premise: the stored mode opens lyrics") { shown() }
        sheetUp()
        assertEquals("premise: the sheet shows the stored offset", "+250 MS", offsetShown())
        hudUp()
        plus()
        exit()
        assertEquals("the same value is kept again", listOf(350, 350), held.sets)
        assertEquals(350, storedMs())
    }

    companion object {
        const val STORED = 250
        const val TYPED = -500
        const val NEAR_MAX = 59_500
        const val MAX_MS = 60_000
        const val HOLD_MS = 1_500L
        const val TAG = "fp-player"
    }
}
