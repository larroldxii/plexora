package com.plexora.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.IOException

// Songs that are in the Plex library more than once, for the Duplicates page: found by artist,
// title and length, and the copies that aren't wanted deleted, file and all. That can't be undone:
// every copy is looked at again right before, and none goes unless one that stays is really there.
// (The Windows app has the same in core/src/duplicates.rs.)

/** Which file it is, for deleting it: the song's Plex key, the number of this version of it (a song can have several) and the file on the server. */
data class CopyId(val key: String, val media: String, val file: String)

/** One file of a song. */
data class SongCopy(val id: CopyId, val song: Track, val size: Long = 0) {
    val lossless: Boolean get() = song.codec in LOSSLESS
}

/** A song there's more than one copy of, the best sounding first. */
data class Duplicate(val copies: List<SongCopy>) {
    val title: String get() = copies[0].song.title
    val artist: String get() = copies[0].song.artist

    /** Two of them are on the same album (not, say, on a single and on the album). */
    val sameAlbum: Boolean get() = copies.distinctBy { it.song.albumKey }.size < copies.size

    /** The first copy sounds better than the others. */
    val better: Boolean get() = copies[0].lossless != copies[1].lossless || copies[0].song.bitrate > copies[1].song.bitrate
}

/** [kept]: the ones of which every copy is to be kept (a copy that's new since then brings its song back). [allowed]: the server lets apps delete files (Plex's "Allow media deletion"). [checked]: how many songs were looked through. */
data class FoundDuplicates(val songs: List<Duplicate>, val allowed: Boolean, val checked: Int, val kept: List<Duplicate> = emptyList())

/** What came of deleting copies of a song. [error]: why the others are still there, or "". [refused]: the server doesn't let apps delete. [playlists]: how many have the copy that's kept in place of a deleted one. */
data class Deleted(val gone: List<CopyId>, val error: String = "", val refused: Boolean = false, val playlists: Int = 0)

/** Copies of one recording differ this much in length at most (milliseconds). */
private const val APART = 3000

/**
 * The label in Plex of the songs whose copies are all wanted ("Keep both"). It's there, and not on
 * this device, so that none of the user's devices asks about them again.
 */
private const val KEPT = "Plexora kept"

private val LOSSLESS = setOf("flac", "alac", "wav", "aiff", "pcm", "ape", "wavpack")
private val IDLE = setOf("remaster", "remastered", "explicit", "album")
private val IDLE_BESIDE = IDLE + setOf("version", "digital", "digitally")

// (Letters and numbers of every script, "Ⅱ" and "²" too: they can be all that tells two titles apart.)
private fun counts(c: Int) = Character.isAlphabetic(c) || when (Character.getType(c).toByte()) {
    Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
    else -> false
}

private fun words(s: String): List<String> {
    val out = StringBuilder()
    s.lowercase().codePoints().forEach { if (counts(it)) out.appendCodePoint(it) else out.append(' ') }
    return out.split(' ').filter { it.isNotEmpty() }
}

/** Whether a note in a title ("Remastered 2011", "feat. X", "Explicit") says nothing about which recording it is. */
private fun idleNote(note: String): Boolean {
    val words = words(note)
    if (words.firstOrNull() in setOf("feat", "ft", "featuring")) return true
    return words.any { it in IDLE } && words.all { w -> w in IDLE_BESIDE || w.length == 4 && w.all { it in '0'..'9' } }
}

/**
 * A title to compare by. Everything that may tell two recordings apart stays in it ("(Live)",
 * "(Part 2)"): it decides what's offered for deleting, so it's stricter than [plainTitle].
 */
internal fun titleKey(title: String): String {
    val rest = StringBuilder()
    val note = StringBuilder()
    var depth = 0
    for (c in title) when {
        c == '(' || c == '[' -> {
            depth++
            note.append(' ')
        }
        (c == ')' || c == ']') && depth > 0 -> {
            depth--
            note.append(' ')
            if (depth == 0) {
                if (!idleNote(note.toString())) rest.append(note)
                note.clear()
            }
        }
        depth > 0 -> note.append(c)
        else -> rest.append(c)
    }
    rest.append(note) // (a bracket never closed)
    val parts = rest.split(" - ")
    val t = (parts.take(1) + parts.drop(1).filterNot(::idleNote)).joinToString(" ").lowercase()
    val end = listOf(" feat. ", " feat ", " ft. ", " featuring ").map { t.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: t.length
    return words(t.take(end)).joinToString("").ifEmpty { title.trim().lowercase() }
}

/** The first artist credited, to compare by. */
private fun artistKey(artist: String): String = credits(artist).let { it.getOrNull(1) ?: it.firstOrNull() }.orEmpty()

/** The songs among [copies] that are there more than once. */
internal fun duplicatesIn(copies: List<SongCopy>): List<Duplicate> {
    val out = ArrayList<Duplicate>()
    copies.filter { it.id.file.isNotEmpty() && it.song.durationMs > 0 && it.song.title.isNotBlank() && artistKey(it.song.artist).isNotEmpty() }
        .distinctBy { it.id.file } // One file listed twice isn't two copies: deleting one would delete both.
        .groupBy { artistKey(it.song.artist) to titleKey(it.song.title) }
        .values.forEach { all ->
            var left = all.sortedBy { it.song.durationMs }
            while (left.isNotEmpty()) {
                val (same, rest) = left.partition { it.song.durationMs - left[0].song.durationMs <= APART }
                left = rest
                if (same.size > 1) out += Duplicate(same.sortedWith(BEST))
            }
        }
    return out.sortedWith(compareBy({ it.artist.lowercase() }, { it.title.lowercase() }, { it.copies[0].id.file }))
}

private val BEST = compareByDescending<SongCopy> { it.lossless }.thenByDescending { it.song.bitrate }.thenByDescending { it.song.rating }.thenByDescending { it.song.plays }.thenBy { it.id.file }

class Duplicates(private val plex: PlexClient, private val library: Library, private val lists: Playlists = Playlists(plex)) {
    /** Reads every song from Plex and finds the ones that are there more than once. */
    fun find(): FoundDuplicates {
        val songs = plex.paged("/library/sections/${plex.section}/all", "type" to "10")
        val allowed = plex.get("/")["MediaContainer"]["allowMediaDeletion"].flag
        val copies = songs.flatMap { t ->
            t["Media"].items.map { m ->
                val song = track(JsonObject(t.jsonObject + ("Media" to JsonArray(listOf(m)))))
                SongCopy(
                    CopyId(song.key, m["id"].text, m["Part"].at(0)["file"].text),
                    song.copy(durationMs = m["duration"].long.takeIf { it > 0 } ?: song.durationMs),
                    m["Part"].items.sumOf { it["size"].long },
                )
            }
        }
        val keep = plex.paged("/library/sections/${plex.section}/all", "type" to "10", "label" to KEPT).mapTo(HashSet()) { it["ratingKey"].text }
        val (kept, found) = duplicatesIn(copies).partition { d -> d.copies.all { it.id.key in keep } }
        return FoundDuplicates(found, allowed, songs.size, kept)
    }

    /** Keeps all the copies of a song and doesn't bring them up again, or does again. */
    fun keep(d: Duplicate, keep: Boolean) {
        // (this adds to the labels a song has, or takes only this one off)
        val label = if (keep) "label[0].tag.tag" else "label[].tag.tag-"
        try {
            plex.call("PUT", "/library/sections/${plex.section}/all", "type" to "10", "id" to d.copies.map { it.id.key }.distinct().joinToString(","), label to KEPT)
        } catch (e: IOException) {
            if (listOf(" 401 ", " 403 ").any { it in e.message.orEmpty() }) throw PlexException("Only the Plex server's owner can do that.", e)
            throw e
        }
    }

    /** A version of a song as Plex finds it now: its file, whether that's on the disk, and how many versions the song has. */
    private class Now(val file: String, val there: Boolean, val versions: Int)

    private fun now(ids: List<CopyId>): Map<Pair<String, String>, Now> {
        val v = try {
            plex.get("/library/metadata/${ids.map { it.key }.distinct().joinToString(",")}", "checkFiles" to "1")
        } catch (e: NotThereException) {
            return emptyMap() // (none of them are there)
        }
        val out = HashMap<Pair<String, String>, Now>()
        for (t in plex.itemsOf(v)) {
            val media: List<JsonElement> = t["Media"].items
            for (m in media) {
                val files = m["Part"].items
                out[t["ratingKey"].text to m["id"].text] = Now(files.firstOrNull()["file"].text, files.isNotEmpty() && files.all { it["exists"].flag }, media.size)
            }
        }
        return out
    }

    /** The playlists each song is in, for [delete]. */
    fun playlists(): Map<String, List<String>> = lists.ofSongs()

    /**
     * Deletes copies of a song from Plex and from the server's disk, once it's sure that one of [keep] is
     * there to stay. Before that, the first of those that's there takes their place in the playlists they're
     * in ([inLists]: each song's, by its key), as Plex takes a deleted song out of them.
     */
    fun delete(keep: List<CopyId>, delete: List<CopyId>, inLists: Map<String, List<String>> = emptyMap()): Deleted {
        if (keep.isEmpty() || delete.any { d -> keep.any { it == d || it.file == d.file } }) throw PlexException("One copy of the song has to stay.")
        val now = now(keep + delete)
        fun at(c: CopyId) = now[c.key to c.media]
        val kept = keep.find { k -> at(k)?.let { it.there && it.file == k.file } == true }
            ?: throw PlexException("The copy to keep isn't on the server any more, so nothing was deleted. Search again.")
        // A song goes as a whole when all its versions do; otherwise only that version of it.
        fun whole(key: String) = delete.filter { x -> x.key == key && at(x)?.file == x.file }.distinct().let { l -> l.isNotEmpty() && l.size == at(l[0])!!.versions }
        val going = delete.map { it.key }.filterTo(HashSet(), ::whole)
        val stays = keep.mapTo(HashSet()) { it.key }
        val standIns = ArrayList<Playlists.StandIn>()
        try {
            for (p in going.flatMap { inLists[it].orEmpty() }.distinct()) lists.standIn(p, going, stays, kept.key)?.let { standIns += it }
        } catch (e: IOException) {
            standIns.forEach(lists::takeOut)
            throw PlexException("The copy you keep couldn't be put into a playlist, so this song's copies were left alone. (${e.message})", e)
        }
        val gone = ArrayList<CopyId>()
        val done = HashSet<String>()
        var error = ""
        var refused = false
        for (d in delete) {
            val it = at(d)
            if (it == null) {
                gone += d // (deleted by someone else meanwhile)
                continue
            }
            if (it.file != d.file) {
                error = "Some copies have changed since the search, so they were left alone. Search again."
                continue
            }
            val path = "/library/metadata/${d.key}" + if (whole(d.key)) "" else "/media/${d.media}"
            if (done.add(path)) try {
                plex.call("DELETE", path)
            } catch (e: IOException) {
                if (" 403 " in e.message.orEmpty()) {
                    error = "Your Plex server doesn't let apps delete files. The server's owner can change that in Plex: Settings, then Library, then \"Allow media deletion\"."
                    refused = true
                    break
                }
                // (it may have gone all the same)
                val left = try {
                    d.key to d.media in now(listOf(d))
                } catch (x: IOException) {
                    true
                }
                if (left) {
                    error = e.message ?: "Plex didn't delete it."
                    break
                }
            }
            gone += d
        }
        val (used, left) = standIns.partition { s -> gone.any { it.key == s.of } }
        left.forEach(lists::takeOut) // (the songs they're there for stayed)
        if (gone.isNotEmpty()) library.forgetSongs()
        return Deleted(gone, error, refused, used.size)
    }
}
