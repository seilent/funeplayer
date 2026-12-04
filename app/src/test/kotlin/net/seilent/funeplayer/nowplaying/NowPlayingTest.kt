package net.seilent.funeplayer.nowplaying

import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class NowPlayingTest {
    private fun bitmap(color: Int = Color.BLUE) = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun state(s: Int, pos: Long = 5_000, speed: Float = 1f, at: Long = 1_000, actions: Long = 0) =
        PlaybackState.Builder().setState(s, pos, speed, at).setActions(actions).build()

    @Test
    fun metadataAndStateMapIntoPlaying() {
        val art = bitmap()
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Song")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Band")
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "Record")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
            .build()
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT
        val p = Playing.of("com.example.music", null, meta, state(PlaybackState.STATE_PLAYING, actions = actions))
        assertEquals("com.example.music", p.pkg)
        assertEquals("Song", p.title)
        assertEquals("Band", p.artist)
        assertEquals("Record", p.album)
        assertSame(art, p.art?.bitmap)
        assertEquals(200_000L, p.duration)
        assertEquals(PlaybackState.STATE_PLAYING, p.state)
        assertTrue(p.playing)
        assertEquals(actions, p.actions)
        assertEquals(5_000L, p.position)
        assertEquals(1_000L, p.anchor)
        assertEquals(7_000L, p.at(3_000))
        assertEquals(200_000L, p.at(1_000_000))
    }

    @Test
    fun pausedStaysAtItsPosition() {
        val p = Playing.of("x", null, null, state(PlaybackState.STATE_PAUSED))
        assertFalse(p.playing)
        assertEquals(5_000L, p.at(60_000))
    }

    @Test
    fun speedScalesTheAnchor() {
        val p = Playing.of("x", null, null, state(PlaybackState.STATE_PLAYING, speed = 2f))
        assertEquals(9_000L, p.at(3_000))
    }

    @Test
    fun artPrefersArtThenAlbumArtThenIcon() {
        val a = bitmap()
        val b = bitmap()
        val c = bitmap()
        val all = MediaMetadata.Builder().putBitmap(MediaMetadata.METADATA_KEY_ART, a).putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, b)
            .putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, c).build()
        assertSame(a, Playing.of("x", null, all, null).art?.bitmap)
        val icon = MediaMetadata.Builder().putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, c).build()
        assertSame(c, Playing.of("x", null, icon, null).art?.bitmap)
    }

    @Test
    fun displayKeysFillMissingTitleAndArtist() {
        val meta = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, "Shown")
            .putString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST, "Various").build()
        val p = Playing.of("x", null, meta, null)
        assertEquals("Shown", p.title)
        assertEquals("Various", p.artist)
        assertNull(p.album)
        assertNull(p.art)
    }

    @Test
    fun emptySessionMapsToNone() {
        val p = Playing.of("x", null, null, null)
        assertNull(p.title)
        assertEquals(PlaybackState.STATE_NONE, p.state)
        assertEquals(PlaybackState.PLAYBACK_POSITION_UNKNOWN, p.position)
        assertEquals(PlaybackState.PLAYBACK_POSITION_UNKNOWN, p.at(10_000))
        assertEquals(0L, p.duration)
        assertEquals(0L, p.actions)
    }

    @Test
    fun accessIntentNamesTheListener() {
        val ctx = RuntimeEnvironment.getApplication()
        val i = NowPlaying.accessIntent(ctx)
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS, i.action)
        assertEquals(ComponentName(ctx, Listener::class.java).flattenToString(), i.getStringExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME))
    }

    @Test
    fun noAccessMeansNoSessions() {
        val ctx = RuntimeEnvironment.getApplication()
        assertFalse(NowPlaying.granted(ctx))
        NowPlaying.start(ctx)
        assertEquals(emptyList<Playing>(), NowPlaying.sessions.value)
    }

    @Test
    fun equalityIgnoresBitmapIdentity() {
        val one = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Song").putBitmap(MediaMetadata.METADATA_KEY_ART, bitmap()).build()
        val two = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Song").putBitmap(MediaMetadata.METADATA_KEY_ART, bitmap()).build()
        val red = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Song").putBitmap(MediaMetadata.METADATA_KEY_ART, bitmap(Color.RED)).build()
        val s = state(PlaybackState.STATE_PLAYING)
        assertEquals(Playing.of("x", null, one, s), Playing.of("x", null, two, s))
        assertNotEquals(Playing.of("x", null, one, s), Playing.of("x", null, red, s))
        assertEquals(Playing.of("x", null, one, s), Playing.of("x", null, one, state(PlaybackState.STATE_PLAYING)))
    }

    @Test
    fun artIsReusedWhenThePixelsMatch() {
        val old = Playing.artOf(null, MediaMetadata.Builder().putBitmap(MediaMetadata.METADATA_KEY_ART, bitmap()).build())
        val same = MediaMetadata.Builder().putBitmap(MediaMetadata.METADATA_KEY_ART, bitmap()).build()
        assertSame(old, Playing.artOf(old, same))
        val red = MediaMetadata.Builder().putBitmap(MediaMetadata.METADATA_KEY_ART, bitmap(Color.RED)).build()
        assertNotEquals(old, Playing.artOf(old, red))
        assertNull(Playing.artOf(old, null))
    }

    @Test
    fun openAccessFromTheAppContextStartsANewTask() {
        val ctx = RuntimeEnvironment.getApplication()
        assertTrue(NowPlaying.openAccess(ctx))
        val i = shadowOf(ctx).nextStartedActivity
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS, i.action)
        assertTrue(i.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }
}
