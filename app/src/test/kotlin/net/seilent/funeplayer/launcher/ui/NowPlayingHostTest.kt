package net.seilent.funeplayer.launcher.ui

import android.media.session.PlaybackState
import net.seilent.funekit.kit.Play
import net.seilent.funekit.api.PlayerState
import net.seilent.funeplayer.nowplaying.Playing
import net.seilent.funekit.screens.host.playOf
import net.seilent.funekit.screens.music.nowplaying.NpFeed
import net.seilent.funekit.screens.music.nowplaying.Variant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NowPlayingHostTest {
    private fun session(pkg: String, playing: Boolean) =
        Playing(pkg, "t", "a", "b", null, DURATION, if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, 0, 0, 1f, 0, null)

    @Test
    fun phoneOfSkipsTheOwnPackage() {
        val own = session(OWN, true)
        val other = session(OTHER, false)
        assertEquals(other, phoneOf(listOf(own, other), OWN))
        assertNull(phoneOf(listOf(own), OWN))
    }

    @Test
    fun theStatusPlayStateFollowsTheFeed() {
        val paused = PlayerState(track = 1, queueSize = 1)
        assertEquals(Play.None, playOf(null))
        assertEquals(Play.None, playOf(NpFeed.Own(PlayerState())))
        assertEquals(Play.Playing, playOf(Variant.pick(paused.copy(playing = true), null)))
        assertEquals(Play.Paused, playOf(Variant.pick(paused, phoneTrack(session(OTHER, false), OTHER))))
        assertEquals(Play.Playing, playOf(Variant.pick(paused, phoneTrack(session(OTHER, true), OTHER))))
        assertEquals(Play.Paused, playOf(Variant.pick(null, phoneTrack(session(OTHER, false), OTHER))))
    }

    private companion object {
        const val OWN = "net.seilent.funeplayer"
        const val OTHER = "org.example.radio"
        const val DURATION = 240_000L
    }
}
