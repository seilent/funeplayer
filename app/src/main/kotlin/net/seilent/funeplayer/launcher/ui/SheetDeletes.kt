package net.seilent.funeplayer.launcher.ui

import net.seilent.funekit.api.Disconnected
import net.seilent.funekit.api.Kind
import net.seilent.funekit.screens.music.overlay.DeleteDone
import net.seilent.funekit.screens.music.overlay.SheetDelete
import net.seilent.funekit.screens.music.overlay.SheetKind
import net.seilent.funekit.screens.music.overlay.SheetTarget
import net.seilent.funeplayer.client.Deletes
import net.seilent.funeplayer.wire.DelAnswer
import net.seilent.funeplayer.wire.Reply

internal const val NO_WRITE = "no write access"
internal const val NO_WRITE_HINT = "settings > library > library folders"

internal suspend fun sheetDeleteOf(t: SheetTarget, d: Deletes): SheetDelete? = when (t.kind) {
    SheetKind.Song -> t.track?.let { track -> SheetDelete(0, null) { deleted { d.delete(Kind.Song, track, t.generation, 1) } } }
    SheetKind.Album -> d.offer(t.id, t.generation)?.let { o -> SheetDelete(o.songs, o.artist) { deleted { d.delete(Kind.Album, t.id, t.generation, o.songs) } } }
    SheetKind.Book -> d.offer(t.id, t.generation)?.let { o -> SheetDelete(o.songs, o.artist, o.files) { deleted { d.delete(Kind.Album, t.id, t.generation, o.songs) } } }
    SheetKind.Chapter -> t.track?.let { track ->
        d.chapterOffer(track, t.generation)?.let { o -> SheetDelete(0, null, file = o.file, chapters = o.chapters) { deleted { d.delete(Kind.Song, track, t.generation, o.chapters) } } }
    }
    else -> null
}

internal suspend fun sheetDeletingOf(t: SheetTarget, d: Deletes): Boolean = when (t.kind) {
    SheetKind.Song, SheetKind.Chapter -> t.track?.let { track -> d.deleting(Kind.Song, track, t.generation) } == true
    SheetKind.Album, SheetKind.Book -> d.deleting(Kind.Album, t.id, t.generation)
    else -> false
}

private suspend fun deleted(call: suspend () -> Reply.Deleted): DeleteDone = try {
    doneOf(call())
} catch (e: Disconnected) {
    DeleteDone.Refused
}

internal fun doneOf(r: Reply.Deleted): DeleteDone = when (r.answer) {
    DelAnswer.Done -> DeleteDone.Done
    DelAnswer.Partly -> DeleteDone.Partly(r.kept)
    DelAnswer.Refused -> DeleteDone.Refused
    DelAnswer.ReadOnly -> DeleteDone.ReadOnly
    DelAnswer.Cue -> DeleteDone.Cue
    DelAnswer.NoCard -> DeleteDone.NoCard
    DelAnswer.NoWrite -> DeleteDone.Words(NO_WRITE, NO_WRITE_HINT)
    DelAnswer.Running -> DeleteDone.Done
}
