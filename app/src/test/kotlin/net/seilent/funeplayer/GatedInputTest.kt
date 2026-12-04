package net.seilent.funeplayer

import android.content.Intent
import android.os.SystemClock
import android.view.ActionMode
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuInflater
import android.view.MotionEvent
import android.view.SearchEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import net.seilent.funekit.kit.motion.MoveEnds
import net.seilent.funekit.kit.motion.MoveForms
import net.seilent.funekit.kit.stack.InputGate
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.screens.host.IdleClock
import net.seilent.funeplayer.widget.CoverLaunch
import net.seilent.funeplayer.widget.CoverSeamRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.lang.reflect.Proxy
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GatedInputTest {
    @get:Rule
    val seams = CoverSeamRule()

    private val app = RuntimeEnvironment.getApplication() as FuneApp
    private val calls = mutableListOf<String>()
    private val cb = Proxy.newProxyInstance(Window.Callback::class.java.classLoader, arrayOf(Window.Callback::class.java)) { _, m, _ ->
        calls += m.name
        zero(m.returnType)
    } as Window.Callback

    @Before
    fun clean() {
        SafeHome.retry(app)
    }

    private fun zero(t: Class<*>): Any? = when (t) {
        java.lang.Boolean.TYPE -> false
        Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Short.TYPE -> 0.toShort()
        java.lang.Byte.TYPE -> 0.toByte()
        Character.TYPE -> ' '
        else -> null
    }

    private fun stub(t: Class<*>): Any = Proxy.newProxyInstance(t.classLoader, arrayOf(t)) { _, m, _ -> zero(m.returnType) }

    private val mode = object : ActionMode() {
        override fun setTitle(title: CharSequence?) = Unit

        override fun setTitle(resId: Int) = Unit

        override fun setSubtitle(subtitle: CharSequence?) = Unit

        override fun setSubtitle(resId: Int) = Unit

        override fun setCustomView(view: View?) = Unit

        override fun invalidate() = Unit

        override fun finish() = Unit

        override fun getMenu(): Menu = stub(Menu::class.java) as Menu

        override fun getTitle(): CharSequence = ""

        override fun getSubtitle(): CharSequence = ""

        override fun getCustomView(): View = View(app)

        override fun getMenuInflater(): MenuInflater = MenuInflater(app)
    }

    private fun arg(t: Class<*>): Any? = when {
        t.isPrimitive -> zero(t)
        t == MotionEvent::class.java -> MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 1f, 1f, 0)
        t == KeyEvent::class.java -> KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)
        t == View::class.java -> View(app)
        t == WindowManager.LayoutParams::class.java -> WindowManager.LayoutParams()
        t == ActionMode::class.java -> mode
        t == SearchEvent::class.java -> SearchEvent(null)
        t == AccessibilityEvent::class.java -> AccessibilityEvent.obtain()
        java.util.List::class.java.isAssignableFrom(t) -> ArrayList<Any>()
        t.isInterface -> stub(t)
        else -> throw AssertionError("no argument for ${t.name}")
    }

    @Test
    fun everyCallbackMemberReachesTheOriginal() {
        val w = gated(cb, InputGate())
        val members = Window.Callback::class.java.methods
        assertTrue("premise: the callback has members", members.size > 10)
        for (m in members) {
            calls.clear()
            m.invoke(w, *m.parameterTypes.map(::arg).toTypedArray())
            assertEquals("${m.name} reaches the original once", listOf(m.name), calls)
        }
    }

    @Test
    fun touchGenericMotionAndKeysWaitWhileAPlayOpenHolds() {
        val gate = InputGate()
        val stack = PageStack<String>(MoveForms(), { PageKind.Hub }, gate = gate) { MoveEnds() }.also { it.pages.add(HUB) }
        val w = gated(cb, gate)
        w.dispatchTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 1f, 1f, 0))
        w.dispatchTouchEvent(MotionEvent.obtain(0L, 1L, MotionEvent.ACTION_UP, 1f, 1f, 0))
        assertEquals("premise: with no play open the touch passes", listOf("dispatchTouchEvent", "dispatchTouchEvent"), calls)
        calls.clear()
        stack.pushOpen(NP, 0L, BOUND)
        w.dispatchTouchEvent(MotionEvent.obtain(2L, 2L, MotionEvent.ACTION_DOWN, 1f, 1f, 0))
        w.dispatchGenericMotionEvent(MotionEvent.obtain(3L, 3L, MotionEvent.ACTION_HOVER_MOVE, 1f, 1f, 0))
        w.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
        assertTrue("held while the play open waits", calls.isEmpty())
        w.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP))
        assertEquals("a volume key passes at once", listOf("dispatchKeyEvent"), calls)
    }

    @Test
    fun everyTouchAndKeyStampsTheClockBeforeTheGate() {
        val gate = InputGate()
        val stack = PageStack<String>(MoveForms(), { PageKind.Hub }, gate = gate) { MoveEnds() }.also { it.pages.add(HUB) }
        val idle = IdleClock(SystemClock.uptimeMillis())
        val w = gated(cb, gate, idle)
        stack.pushOpen(NP, 0L, BOUND)
        ShadowSystemClock.advanceBy(Duration.ofMillis(STEP_MS))
        w.dispatchTouchEvent(MotionEvent.obtain(2L, 2L, MotionEvent.ACTION_DOWN, 1f, 1f, 0))
        assertTrue("premise: the gate queues the down", calls.isEmpty())
        assertEquals("a queued down stamps", SystemClock.uptimeMillis(), idle.last)
        assertTrue("and holds the clock", idle.held)
        ShadowSystemClock.advanceBy(Duration.ofMillis(STEP_MS))
        w.dispatchGenericMotionEvent(MotionEvent.obtain(3L, 3L, MotionEvent.ACTION_HOVER_MOVE, 1f, 1f, 0))
        assertEquals("a queued motion stamps", SystemClock.uptimeMillis(), idle.last)
        ShadowSystemClock.advanceBy(Duration.ofMillis(STEP_MS))
        w.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
        assertTrue("premise: the gate queues the key", calls.isEmpty())
        assertEquals("a queued key stamps", SystemClock.uptimeMillis(), idle.last)
    }

    @Test
    fun mainActivityWrapsItsWindowCallbackAfterCreateAndPutsItBackAtDestroy() {
        val c = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)).create()
        val a = c.get()
        assertNotSame("wrapped after create", a, a.window.callback)
        c.destroy()
        assertSame("the original back after destroy", a, a.window.callback)
    }

    @Test
    fun coverActivityWrapsItsWindowCallbackAfterCreateAndPutsItBackAtDestroy() {
        CoverLaunch.onCover = { true }
        val c = Robolectric.buildActivity(CoverActivity::class.java, Intent(app, CoverActivity::class.java)).create()
        val a = c.get()
        assertNotSame("wrapped after create", a, a.window.callback)
        c.destroy()
        assertSame("the original back after destroy", a, a.window.callback)
    }

    private companion object {
        const val HUB = "hub"
        const val NP = "np"
        const val BOUND = 500L
        const val STEP_MS = 1000L
    }
}
