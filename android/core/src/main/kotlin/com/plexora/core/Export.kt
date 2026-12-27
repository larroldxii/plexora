package com.plexora.core

/**
 * A playlist as a CSV file, with the headings that playlist-transfer tools such as TuneMyMusic and
 * Soundiiz recognise. The same as the Windows app saves (core/src/export.rs). Plex doesn't give a
 * song's ISRC, so that column is empty.
 */
fun playlistCsv(title: String, songs: List<Track>): String = buildString {
    append("Track name,Artist name,Album,Playlist name,ISRC,Duration\r\n")
    for (t in songs) {
        val s = t.durationMs / 1000
        append(listOf(t.title, t.artist, t.album, title, "", "%d:%02d".format(s / 60, s % 60)).joinToString(",", transform = ::field)).append("\r\n")
    }
}

private fun field(s: String) = if (s.any { it in ",\"\n\r" }) "\"${s.replace("\"", "\"\"")}\"" else s

/** [title] as a file's name, on any system. */
fun fileName(title: String): String = title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ").replace(Regex(" +"), " ").trim(' ', '.').take(80).ifEmpty { "Playlist" }
