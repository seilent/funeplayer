package net.seilent.funeplayer.launcher.ui

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funeplayer.wire.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class PasteLinkTest : VolumeRig() {
    private lateinit var menu: Menu
    private val photos = PickPageTest.PickPhotos(Answer.PickFor(listOf(ARTIST), listOf("")))

    private fun artHold() {
        val g = NpLayout(np)
        val x = np.left - page.left + g.artX + g.artSide / 2f
        val y = g.artY + g.artSide / 2f
        sync()
        val d = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, x, y, d)
        frames(HOLD_MS)
        send(MotionEvent.ACTION_UP, x, y, d)
        settle()
    }

    private fun sheet(vararg items: String) {
        until("premise: the sheet ${items.toList()} is up") { stack.overlay?.kind == OverKind.Sheet && stack.phase == Phase.Rest && menu.items == items.toList() }
        settle()
    }

    private fun item(word: String): Float {
        val i = menu.items.indexOf(word)
        assertTrue("premise: the sheet offers $word", i >= 0)
        val pitch = px(Tok.settingsPitch, page.ppu)
        return menu.bottomPx - px(Tok.edge, page.ppu) - (menu.items.size - i) * pitch + pitch / 2f
    }

    @Test
    fun pasteLinkFromNowPlayingsPhotoSheetOpensItsTypedEntry() {
        launcher(onMenu = { menu = it }, photos = { photos })
        playing()
        toNp()
        artHold()
        sheet(PICK_IMAGE)
        tap(page.widthPx / 2f, item(PICK_IMAGE))
        settle()
        sheet(PASTE_LINK, BROWSE, FROM_GALLERY)
        tap(page.widthPx / 2f, item(PASTE_LINK))
        settle()
        assertEquals("paste link opens its typed entry", OverKind.Keyboard, stack.overlay?.kind)
        assertTrue("premise: now playing stays the top", stack.top?.let(::isNp) == true)
        rule.onNode(hasSetTextAction()).assertIsFocused()
    }

    private companion object {
        const val ARTIST = "Utada Hikaru"
        const val PICK_IMAGE = "pick image"
        const val PASTE_LINK = "paste link"
        const val BROWSE = "browse"
        const val FROM_GALLERY = "from gallery"
        const val HOLD_MS = 1_500L
    }
}
