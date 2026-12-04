package net.seilent.funeplayer

import net.seilent.funekit.artist.ArtExtension
import net.seilent.funeplayer.youtube.YouTubeArt

fun artExtensions(log: (String) -> Unit): List<ArtExtension> = listOf(YouTubeArt(log))
