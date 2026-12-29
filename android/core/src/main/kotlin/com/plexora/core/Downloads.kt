package com.plexora.core

import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.security.MessageDigest

enum class DownloadKind { PLAYLIST, ALBUM, SONG }

/** Something kept on this device to play without the server. */
@Serializable
data class Download(
    val kind: DownloadKind,
    /** Plex's number for the playlist, album or song. */
    val key: String,
    val title: String,
    val subtitle: String = "",
    val thumb: String = "",
    /** As MP3 320, which is smaller; else the original files. */
    val mp3: Boolean = false,
    val smart: Boolean = false,
    val tracks: List<Track> = emptyList(),
    /** Still to be fetched, or fetched again for what's new in it. */
    val pending: Boolean = true,
    /** How many of its songs couldn't be fetched, and why the first one couldn't. */
    val failed: Int = 0,
    val error: String = "",
    /** A playlist's song count and time of its last change, as Plex listed them when it was fetched. */
    val listed: Int = 0,
    val updated: Long = 0,
) {
    val id: String get() = "$kind/$key"
}

data class DownloadsState(
    val items: List<Download> = emptyList(),
    /** The songs that are here, by key, and their sizes in bytes. */
    val saved: Map<String, Long> = emptyMap(),
    /** The [Download.id] being fetched now. */
    val active: String? = null,
    /** Why nothing is being fetched though something is pending. */
    val waiting: String = "",
) {
    val bytes: Long get() = saved.values.sum()
    operator fun get(id: String): Download? = items.find { it.id == id }
    fun savedOf(d: Download): Int = d.tracks.count { it.key in saved }
}

/** A song's lyrics as they're kept with it. No [lyrics] means that there were none. */
@Serializable
data class SavedLyrics(
    val lyrics: Lyrics? = null,
    /** LRCLIB was asked too. */
    val online: Boolean = false,
)

/**
 * The songs kept on this device. Each is saved once, however many downloads have it, in a folder for
 * its server (songs' numbers are the server's own). A file's name says which song it is and whether
 * it's the original ("123.original.flac") or was made smaller ("123.small.mp3"); downloads.json
 * lists the downloads with their songs, so they can be shown and played with no server. Their covers
 * ("cover-….") and lyrics ("lyrics-123.json") are beside them.
 */
class Downloads(
    private val plex: PlexClient,
    private val root: File,
    /** Finds the lyrics saved with the songs. */
    private val lyrics: LyricsFinder? = null,
    /** Told of each song that was saved. */
    private val onSaved: (Track) -> Unit = {},
    private val read: (Download) -> List<Track>,
) {
    @Serializable
    private data class Saved(val items: List<Download> = emptyList())

    private class Shelf(val server: String, val dir: File, var items: List<Download>, val files: Map<String, File>)

    private var shelf: Shelf? = null
    private var active: String? = null
    private var waiting = ""

    /** Told of every change, on whichever thread made it. */
    var onChange: (DownloadsState) -> Unit = {}

    /** Why it shouldn't download now (no Wi-Fi, say), or "" when it may. */
    var holdOff: () -> String = { "" }

    // ---------- what's here ----------

    /** This server's downloads. Null before a server has been picked. */
    private fun shelf(): Shelf? {
        val server = plex.settings.plex.serverId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        if (server.isEmpty()) return null
        shelf?.takeIf { it.server == server }?.let { return it }
        val dir = File(root, server)
        val items = try {
            json.decodeFromString<Saved>(File(dir, LIST).readText()).items
        } catch (e: IOException) {
            emptyList()
        } catch (e: IllegalArgumentException) {
            emptyList()
        }
        return Shelf(server, dir, items, filesIn(dir)).also { shelf = it }
    }

    private fun filesIn(dir: File): Map<String, File> =
        dir.listFiles().orEmpty().filter { it.name.split('.').size == 3 && !it.name.endsWith(PART) && !it.name.startsWith(LYRICS) && it.name != LIST }
            // (the original, when both are here)
            .sortedByDescending { SMALL in it.name }
            .associateBy { it.name.substringBefore('.') }

    private fun stateOf(s: Shelf?) =
        if (s == null) DownloadsState() else DownloadsState(s.items, s.files.mapValues { it.value.length() }, active, waiting)

    @get:Synchronized
    val state: DownloadsState get() = stateOf(shelf())

    /** The song's file on this device. */
    @Synchronized
    fun file(song: String): File? = shelf()?.files?.get(song)?.takeIf { it.isFile }

    /** Whether the song's file here is the smaller one Plex made. */
    fun isSmall(file: File) = SMALL in file.name

    /** The cover at this path on the server, if it was saved with a download. */
    fun cover(path: String): File? = synchronized(this) { shelf()?.dir }?.let { File(it, coverName(path)) }?.takeIf { it.isFile }

    /** The song's lyrics, if they were saved with it. */
    fun lyrics(song: String): SavedLyrics? = synchronized(this) { shelf()?.dir }?.let { readLyrics(File(it, lyricsName(song))) }

    /** Tells [onChange] how things are, after the server was changed, say. */
    fun refresh() = onChange(state)

    private fun change(server: String? = null, f: (List<Download>) -> List<Download>) {
        synchronized(this) {
            val s = shelf() ?: return
            if (server != null && s.server != server) return
            val items = f(s.items)
            if (items != s.items) {
                s.dir.mkdirs()
                writeAtomic(File(s.dir, LIST), json.encodeToString(Saved.serializer(), Saved(items)))
                s.items = items
            }
        }
        refresh()
    }

    /** Reads the folder again after a file came or went. */
    private fun recount() {
        synchronized(this) { shelf?.let { shelf = Shelf(it.server, it.dir, it.items, filesIn(it.dir)) } }
        refresh()
    }

    /**
     * Takes over what the Tauri app downloaded (its offline.json and offline/ in [old]), once. The
     * songs are moved, so nothing is fetched twice. The playlists are pending, to get their covers and
     * what's new in them. A song that only the Tauri app's player could play is fetched again.
     */
    @Synchronized
    fun takeOver(old: File) {
        val list = File(old, "offline.json")
        val s = shelf()
        if (!list.isFile || s == null) return
        val root = try {
            json.parseToJsonElement(list.readText())
        } catch (e: IllegalArgumentException) {
            null
        }
        val files = root["files"]
        val items = root["playlists"].items.filter { it["key"].text.isNotEmpty() }.map { p ->
            Download(
                DownloadKind.PLAYLIST, p["key"].text, p["title"].text, thumb = thumbOf(p["art_url"].text), mp3 = p["quality"].text == "mp3",
                tracks = p["tracks"].items.mapNotNull(::oldTrack), listed = p["listed"].long.toInt(),
            )
        }.filter { it.id !in s.items.map(Download::id) }
        s.dir.mkdirs()
        for (t in items.flatMap { it.tracks }.distinctBy { it.key }) {
            val f = files[t.key]
            val from = File(old, "offline/${f["file"].text.substringAfterLast('/')}")
            if (!from.isFile || t.key in s.files || from.extension != "mp3" && !t.playable) continue
            from.renameTo(File(s.dir, "${t.key.filter { it.isLetterOrDigit() }}.${if (f["quality"].text == "mp3") SMALL else ORIGINAL}.${from.extension}"))
        }
        writeAtomic(File(s.dir, LIST), json.encodeToString(Saved.serializer(), Saved(s.items + items)))
        shelf = null
        // Only now: stopped halfway, it goes on at the next start.
        list.delete()
        File(old, "offline").deleteRecursively()
    }

    // ---------- choosing ----------

    /** Asks for something to be kept; [work] then fetches it. Asked again, it's brought up to date. */
    fun want(d: Download) = change { all ->
        val old = all.find { it.id == d.id }
        val new = d.copy(tracks = d.tracks.ifEmpty { old?.tracks.orEmpty() }, pending = true, failed = 0, error = "")
        if (old == null) all + new else all.map { if (it.id == d.id) new else it }
    }

    /** Stops fetching it; the songs that are here stay. */
    fun stop(id: String) = change { all -> all.map { if (it.id == id) it.copy(pending = false) else it } }

    /** Stops keeping it. Its songs are deleted, except ones another download has. */
    fun remove(id: String) {
        change { all -> all.filter { it.id != id } }
        tidy()
    }

    /** Fetches again the playlists that have changed on the server since. */
    fun follow(playlists: List<Playlist>) = change { all ->
        val now = playlists.associateBy { it.key }
        all.map { d ->
            val p = now[d.key]?.takeIf { d.kind == DownloadKind.PLAYLIST && !d.pending && (it.songs != d.listed || it.updated != d.updated) }
            p?.let { d.copy(title = it.title, thumb = it.thumb, listed = it.songs, updated = it.updated, pending = true) } ?: d
        }
    }

    /** Deletes files that no download has any more. */
    private fun tidy() {
        synchronized(this) {
            val s = shelf() ?: return
            val songs = s.items.flatMapTo(HashSet()) { d -> d.tracks.map { it.key } }
            val covers = s.items.flatMapTo(HashSet()) { d -> (d.tracks.map { it.thumb } + d.thumb).map(::coverName) }
            val words = songs.mapTo(HashSet(), ::lyricsName)
            val kept = s.files.values.toSet()
            for (f in s.dir.listFiles().orEmpty()) {
                val stays = when {
                    f.name.startsWith(LIST) || f.name.endsWith(PART) -> true
                    f.name.startsWith(COVER) -> f.name in covers
                    f.name.startsWith(LYRICS) -> f.name in words
                    else -> f.name.substringBefore('.') in songs && f in kept
                }
                if (!stays) f.delete()
            }
        }
        recount()
    }

    // ---------- fetching ----------

    private class Stopped : PlexException("Stopped")
    private class Full : PlexException("There's no room left on this device.")

    /** Fetches everything that's pending, for as long as it takes. Called on one thread only. */
    fun work() {
        val tried = HashSet<Download>()
        missed = 0
        try {
            while (true) {
                val (server, d) = synchronized(this) {
                    val s = shelf() ?: return
                    s.server to (s.items.firstOrNull { it.pending } ?: return)
                }
                // (it can't be marked as done when the list can't be written: once is enough)
                if (!tried.add(d.copy(tracks = emptyList()))) return
                if (!fetch(server, d)) return
            }
        } catch (e: IOException) {
            synchronized(this) { waiting = "There's no room left on this device." }
        } finally {
            synchronized(this) { active = null }
            refresh()
        }
    }

    /** False when it has to wait. */
    private fun fetch(server: String, d: Download): Boolean {
        synchronized(this) {
            active = d.id
            waiting = holdOff()
            if (waiting.isNotEmpty()) return false
        }
        refresh()
        var failed = 0
        var error = ""
        try {
            val tracks = read(d)
            change(server) { all -> all.map { if (it.id == d.id) it.copy(tracks = tracks) else it } }
            saveCover(server, d.thumb)
            for (t in tracks.distinctBy { it.key }) {
                check(server, d)
                val why = holdOff()
                if (why.isNotEmpty()) {
                    synchronized(this) { waiting = why }
                    return false
                }
                try {
                    saveCover(server, t.thumb)
                    if (!isHere(t, d.mp3)) {
                        save(server, d, t)
                        // (songs that were here already get theirs from saveLyrics: new songs don't wait for them)
                        if (lacksLyrics(server, t)) findLyrics(server, t)
                    }
                } catch (e: NoServerException) {
                    throw e
                } catch (e: Stopped) {
                    throw e
                } catch (e: Full) {
                    throw e
                } catch (e: PlexException) {
                    if (failed++ == 0) error = "${t.title}: ${e.message}"
                }
            }
        } catch (e: NoServerException) {
            synchronized(this) { waiting = "Waiting for your Plex server" }
            return false
        } catch (e: Stopped) {
            return true
        } catch (e: PlexException) {
            // (the list couldn't be read, or there's no room)
            change(server) { all -> all.map { if (it.id == d.id) it.copy(pending = false, error = e.message.orEmpty()) else it } }
            return true
        }
        change(server) { all -> all.map { if (it.id == d.id && it.mp3 == d.mp3) it.copy(pending = false, failed = failed, error = error) else it } }
        tidy()
        return true
    }

    /** Whether it's still wanted, as it was when it was started. */
    @Synchronized
    private fun check(server: String, d: Download) {
        val s = shelf()
        val now = s?.items?.find { it.id == d.id }
        if (s?.server != server || now == null || !now.pending || now.mp3 != d.mp3) throw Stopped()
    }

    /** Here already, as good as asked for: an original does for a smaller one too. */
    private fun isHere(t: Track, mp3: Boolean): Boolean = file(t.key)?.let { mp3 || SMALL !in it.name } == true

    private fun save(server: String, d: Download, t: Track) {
        val song = t.key.filter { it.isLetterOrDigit() }.ifEmpty { throw PlexException("Plex doesn't know that song.") }
        // Plex's relay refuses originals: smaller for now, and the original when it's next brought up to date.
        val small = d.mp3 || plex.overRelay && t.playable
        val convert = small || !t.playable
        val dir = File(root, server).apply { mkdirs() }
        val ext = if (convert) "mp3" else t.part.substringAfterLast('.', "").lowercase().takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) } ?: t.codec
        val out = File(dir, "$song.${if (small) SMALL else ORIGINAL}.$ext")
        val part = File(dir, out.name + PART)
        try {
            plex.download(t, convert) { sound, size ->
                if (dir.usableSpace < maxOf(size, 0) + SPARE) throw Full()
                part.outputStream().use { file ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = sound.read(buffer)
                        if (n < 0) break
                        check(server, d)
                        try {
                            file.write(buffer, 0, n)
                        } catch (e: IOException) {
                            throw Full()
                        }
                    }
                }
            }
            if (part.length() == 0L) throw PlexException("Plex sent an empty file")
            check(server, d)
            if (!part.renameTo(out)) throw PlexException("The file couldn't be saved")
            onSaved(t)
        } finally {
            part.delete()
        }
        recount()
    }

    private fun saveCover(server: String, path: String) {
        val dir = File(root, server)
        val out = File(dir, coverName(path))
        if (path.isEmpty() || out.isFile) return
        try {
            val picture = plex.photo(path, COVER_SIZE)
            dir.mkdirs()
            val part = File(dir, out.name + PART)
            part.writeBytes(picture)
            part.renameTo(out)
        } catch (e: NoServerException) {
            throw e
        } catch (e: IOException) {
            // It does without.
        }
    }

    // ---------- lyrics ----------

    /** The files with nothing more to look for, so they're not read each time. */
    private val settled = HashSet<File>()

    /** How many times in a row LRCLIB couldn't be asked. */
    private var missed = 0

    /**
     * Finds the lyrics of the songs that are here without: ones downloaded before lyrics were saved, or
     * while LRCLIB was away. Called on the same thread as [work], and makes way for it.
     */
    fun saveLyrics() {
        missed = 0
        val (server, songs) = synchronized(this) {
            val s = shelf() ?: return
            s.server to s.items.flatMap { it.tracks }.distinctBy { it.key }.filter { it.key in s.files }
        }
        for (t in songs) {
            if (!lacksLyrics(server, t)) continue
            val goesOn = synchronized(this) { shelf()?.let { s -> s.server == server && s.items.none { it.pending } } == true }
            if (!goesOn || holdOff().isNotEmpty()) return
            try {
                findLyrics(server, t)
            } catch (e: NoServerException) {
                return
            }
        }
    }

    private fun lacksLyrics(server: String, t: Track): Boolean {
        if (lyrics == null) return false
        val f = File(File(root, server), lyricsName(t.key))
        if (synchronized(this) { f in settled } && f.isFile) return false
        val s = readLyrics(f) ?: return true
        val l = s.lyrics
        val asksOnline = plex.settings.lyricsOnline && !s.online && missed < MISSES
        val lacks = when {
            l != null && (l.synced || l.instrumental) -> false
            asksOnline -> true
            // Someone may have added them since.
            else -> l == null && System.currentTimeMillis() - f.lastModified() > LOOK_AGAIN_MS
        }
        if (!lacks && (s.online || l?.synced == true)) synchronized(this) { settled += f }
        return lacks
    }

    /** Looks as the player does: Plex's, then LRCLIB's when those aren't synced. What can't be asked now is asked another time. */
    private fun findLyrics(server: String, t: Track) {
        val finder = lyrics ?: return
        var unsure = false
        var best = try {
            finder.fromPlex(t)
        } catch (e: NoServerException) {
            throw e
        } catch (e: PlexException) {
            unsure = true
            null
        }
        var asked = false
        if (best?.synced != true && plex.settings.lyricsOnline) {
            if (missed < MISSES) try {
                best = better(best, finder.online(t))
                asked = true
                missed = 0
            } catch (e: PlexException) {
                missed++
            }
            if (!asked) unsure = true
        }
        if (best != null || !unsure) keepLyrics(server, t.key, SavedLyrics(best, asked))
    }

    /** Lyrics the player found: they replace the ones saved with the song, if it's here. */
    fun foundLyrics(song: String, found: Lyrics, online: Boolean) {
        if (file(song) == null) return
        val old = lyrics(song)
        if (old?.lyrics == found || better(found, old?.lyrics) !== found) return
        keepLyrics(synchronized(this) { shelf()?.server } ?: return, song, SavedLyrics(found, online || old?.online == true))
    }

    @Synchronized
    private fun keepLyrics(server: String, song: String, s: SavedLyrics) {
        val shelf = shelf()
        // (it may have been removed meanwhile)
        if (shelf?.server != server || shelf.items.none { d -> d.tracks.any { it.key == song } }) return
        try {
            writeAtomic(File(shelf.dir, lyricsName(song)), json.encodeToString(SavedLyrics.serializer(), s))
        } catch (e: IOException) {
            // It does without.
        }
    }

    private fun readLyrics(f: File): SavedLyrics? = try {
        if (f.isFile) json.decodeFromString(SavedLyrics.serializer(), f.readText()) else null
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun lyricsName(song: String) = "$LYRICS${song.filter { it.isLetterOrDigit() }}.json"

    private fun coverName(path: String) =
        COVER + toHex(MessageDigest.getInstance("SHA-256").digest(path.toByteArray())).take(24)

    companion object {
        /** How wide the saved covers are. */
        const val COVER_SIZE = 800
        private const val LIST = "downloads.json"
        private const val ORIGINAL = "original"
        private const val SMALL = "small"
        private const val PART = ".part"
        private const val COVER = "cover-"
        private const val LYRICS = "lyrics-"

        /** After this many misses in a row LRCLIB is left alone until the next time. */
        private const val MISSES = 3

        /** When a song without lyrics is looked up again. */
        private const val LOOK_AGAIN_MS = 30L * 24 * 60 * 60 * 1000

        /** Room that's always left on the device. */
        private const val SPARE = 200L * 1024 * 1024
    }
}
