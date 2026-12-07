package net.seilent.funeplayer.wire

import net.seilent.funekit.api.Listing

val Listing.live: Boolean
    get() = when (this) {
        Listing.Queue, Listing.Pins, Listing.History, Listing.Favorites, Listing.Playlists, is Listing.PlaylistTracks -> true
        else -> false
    }
