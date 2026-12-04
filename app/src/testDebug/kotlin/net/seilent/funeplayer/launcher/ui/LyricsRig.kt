package net.seilent.funeplayer.launcher.ui

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funeplayer.FuneApp
import net.seilent.funeplayer.launcher.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File

class LyricsApp : FuneApp() {
    override fun onCreate() {
        prefs.setLyricsMode(true)
        super.onCreate()
    }
}

abstract class LyricsRig : VolumeRig() {
    override val set: FakeSet get() = FakeSet.Main

    protected lateinit var menu: Menu

    protected val prefsFile: File get() = File(rule.activity.filesDir, "prefs")

    protected val model get() = models().music.np

    protected fun compose() = launcher(onMenu = { menu = it })

    protected fun id(title: String): Long = runBlocking { fake.library.view().page(Listing.Songs, 0, SONGS).rows.first { it.title == title }.id }

    protected fun read(title: String) = until("premise: the lyrics of $title are read") { model.lyrics.track == id(title) && !model.lyrics.pending }

    protected fun coverIn(title: String) {
        val t = id(title)
        rule.waitUntil(WAIT_MS) {
            frame()
            (model.artKey as? List<*>)?.firstOrNull() == t
        }
    }

    protected fun npOn(vararg titles: String) {
        runBlocking { fake.player.play(titles.map(::id), 0, 0) }
        settle()
        toNp()
        read(titles.first())
    }

    protected fun shown(): Boolean = model.lyrics.shown(false)

    protected fun lines(): List<Long> = model.lyrics.lines.map { it.ms }

    protected fun markTap() {
        until("premise: the lyrics mark shows") { model.markAt(now()) }
        tap(hx(Tok.npArtX + board.npArt + Tok.tileLGutter + Tok.npRing / 2), hy(board.npArtTop + board.npArt - Tok.npRing / 2))
        settle()
    }

    protected fun backRingTap() {
        tap(hx(Tok.npBackRingX + Tok.npBackRing / 2), hy(Tok.npBackRingY + Tok.npBackRing / 2))
        settle()
    }

    protected fun sheetUp() {
        assertTrue("premise: lyrics show", shown())
        tap(hx(Tok.npArtX + board.npArt / 2), hy(board.npArtTop + board.npArt / 2))
        until("premise: the lyrics sheet rises") { stack.overlay?.kind == OverKind.Sheet && stack.phase == Phase.Rest }
        settle()
        assertEquals("premise: the lyrics sheet is up", listOf("offset"), menu.items)
    }

    protected fun rowY(): Float {
        val pitch = px(Tok.settingsPitch, page.ppu)
        return menu.bottomPx - px(Tok.edge, page.ppu) - menu.items.size * pitch + pitch / 2f
    }

    protected fun hudUp() {
        tap(page.widthPx / 2f, rowY())
        settle()
        assertEquals("premise: the offset is in edit", 0, menu.edit)
    }

    protected fun plus() {
        tap(page.widthPx / 2f, px(Tok.overlayPlusY, page.stdPpu).toFloat())
        settle()
    }

    protected fun exit() {
        val c = px(Tok.adjustExit, page.stdPpu) / 2f
        tap(c, c)
        settle()
    }

    protected fun offsetShown(): String = menu.values.single()

    protected fun stored(): String {
        runBlocking { withTimeout(WAIT_MS) { Prefs.of(rule.activity).write(emptyMap()).join() } }
        return prefsFile.readText()
    }

    companion object {
        const val SONGS = 200
        const val WAIT_MS = 5_000L
    }
}
