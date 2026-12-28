package com.plexora.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import kotlin.math.abs
import kotlin.math.roundToLong

/** [ms] is when the line starts (synced lyrics only). An empty [text] is a break between verses. */
@Serializable
data class LyricLine(val ms: Long?, val text: String)

@Serializable
data class Lyrics(
    val lines: List<LyricLine> = emptyList(),
    val synced: Boolean = false,
    val instrumental: Boolean = false,
    /** For the credit under them. */
    val source: String = "",
) {
    /** The line being sung at [ms], or -1 before the first. With [shift], every line starts that much later (earlier when it's below 0). */
    fun lineAt(ms: Long, shift: Int = 0): Int = if (synced) lines.indexOfLast { it.ms != null && it.ms + shift <= ms } else -1
}

/**
 * Finds a song's lyrics: Plex's first ([fromPlex]), then LRCLIB's ([online]) when Plex has none that
 * are synced. LRCLIB is sent the song's title, artist, album and length; Settings can turn it off.
 */
class LyricsFinder(private val plex: PlexClient, private val lrclib: String = "https://lrclib.net/api") {
    fun fromPlex(t: Track): Lyrics? {
        val meta = plex.itemsOf(plex.get("/library/metadata/${t.key}", "includeLyrics" to "1")).firstOrNull()
        val streams = meta["Media"].items.flatMap { it["Part"].items }.flatMap { it["Stream"].items }
            .filter { it["streamType"].long == 4L }
            .sortedBy { !timed(it) }
        var best: Lyrics? = null
        var failed: PlexException? = null
        for (s in streams) {
            val path = s["key"].text.ifEmpty { s["id"].text.ifEmpty { null }?.let { "/library/streams/$it" } } ?: continue
            val body = try {
                decodeText(plex.bytes(path))
            } catch (e: PlexException) {
                failed = e
                continue
            }
            val source = if ("lyricfind" in s["provider"].text.lowercase()) "LyricFind, through Plex" else "Plex"
            best = better(best, parseAny(body).copy(source = source))
            if (best?.synced == true) break
        }
        // (lyrics that couldn't be read aren't the same as none)
        if (best == null && failed != null) throw failed
        return best
    }

    /** LRCLIB: the exact song first, then the closest in length of a search. */
    fun online(t: Track): Lyrics? {
        if (!plex.settings.lyricsOnline || t.title.isBlank() || t.artist.isBlank()) return null
        val seconds = t.durationMs / 1000.0
        var best: Lyrics? = null
        if (seconds > 0 && t.album.isNotBlank()) {
            val exact = ask(
                "/get", "track_name" to t.title.trim(), "artist_name" to t.artist.trim(),
                "album_name" to t.album.trim(), "duration" to "${seconds.roundToLong()}",
            )
            best = better(null, exact?.let(::lrclibEntry))
            if (best != null && (best.synced || best.instrumental)) return best
        }
        val found = ask("/search", "track_name" to cleanTitle(t.title), "artist_name" to t.artist.trim()).items.mapNotNull {
            val d = it["duration"].number ?: 0.0
            val off = if (seconds > 0 && d > 0) abs(d - seconds) else 0.0
            if (off <= 4) Triple(it["syncedLyrics"].text.isBlank(), off, it) else null
        }.sortedWith(compareBy({ it.first }, { it.second }))
        for ((_, _, entry) in found.take(5)) {
            best = better(best, lrclibEntry(entry))
            if (best?.synced == true) break
        }
        return best
    }

    private fun ask(path: String, vararg query: Pair<String, String>): JsonElement? {
        val url = (lrclib + path).toHttpUrl().with(query.toList())
        try {
            plex.http.newCall(Request.Builder().url(url).header("User-Agent", PRODUCT).build()).execute().use {
                if (it.code == 404) return null
                if (!it.isSuccessful) throw PlexException("LRCLIB answered ${it.code}")
                // (a Wi-Fi sign-in page can answer instead, which doesn't mean that there are no lyrics)
                return json.parseToJsonElement(it.body?.string().orEmpty()).takeIf { v -> v is JsonArray || v is JsonObject }
                    ?: throw PlexException("LRCLIB sent something unexpected")
            }
        } catch (e: PlexException) {
            throw e
        } catch (e: IOException) {
            throw PlexException("Couldn't reach LRCLIB for lyrics", e)
        } catch (e: IllegalArgumentException) {
            throw PlexException("LRCLIB sent something unexpected", e)
        }
    }

    private fun timed(s: JsonElement) =
        s["timed"].flag || s["codec"].text.equals("lrc", true) || s["format"].text.equals("lrc", true)
}

/** How far a song's lyrics are moved, in words. */
fun shiftWords(ms: Int): String = when {
    ms == 0 -> "As they came"
    else -> "%.2f".format(java.util.Locale.ROOT, abs(ms) / 1000.0).removeSuffix("0") + " s " + if (ms < 0) "earlier" else "later"
}

/** [found] when it's the first lyrics, or synced where the ones so far aren't. */
fun better(best: Lyrics?, found: Lyrics?): Lyrics? = when {
    found == null || found.lines.isEmpty() && !found.instrumental -> best
    best == null || found.synced && !best.synced -> found
    else -> best
}

internal fun lrclibEntry(v: JsonElement): Lyrics? {
    if (v["instrumental"].flag) return Lyrics(instrumental = true, source = "LRCLIB")
    val synced = parseLrc(v["syncedLyrics"].text)
    if (synced.synced) return synced.copy(source = "LRCLIB")
    val plain = finish(parseLrc(v["plainLyrics"].text).lines, false)
    return if (plain.lines.isEmpty()) null else plain.copy(source = "LRCLIB")
}

private val NOISE = listOf("remaster", "feat.", "feat ", "ft.", "bonus", "version", "deluxe", "mono", "stereo", "explicit", "edit)")

/** The title without what a lyrics search trips over: "(Remastered 2011)", " - 2009 Remaster". */
internal fun cleanTitle(title: String): String {
    fun noisy(s: String) = s.lowercase().let { l -> NOISE.any { it in l } }
    var t = title.trim()
    val dash = t.lastIndexOf(" - ")
    if (dash >= 0 && noisy(t.substring(dash))) t = t.substring(0, dash)
    for ((open, close) in listOf('(' to ')', '[' to ']')) {
        while (true) {
            val a = t.lastIndexOf(open)
            val b = if (a < 0) -1 else t.indexOf(close, a)
            if (b < 0 || !noisy(t.substring(a + 1, b) + ")")) break
            t = t.removeRange(a, b + 1)
        }
    }
    return t.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { title.trim() }
}

/** A text file: UTF-8, or UTF-16 with a mark at its start, else Windows-1252. */
internal fun decodeText(b: ByteArray): String {
    fun starts(vararg x: Int) = b.size >= x.size && x.indices.all { b[it] == x[it].toByte() }
    return when {
        starts(0xEF, 0xBB, 0xBF) -> String(b, 3, b.size - 3, Charsets.UTF_8)
        starts(0xFF, 0xFE) -> String(b, 2, b.size - 2, Charsets.UTF_16LE)
        starts(0xFE, 0xFF) -> String(b, 2, b.size - 2, Charsets.UTF_16BE)
        else -> try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString()
        } catch (e: CharacterCodingException) {
            String(b, Charset.forName("windows-1252"))
        }
    }
}

/** Lyrics in any shape Plex serves: its JSON or XML, or the lyrics file itself (LRC or plain text). */
internal fun parseAny(body: String): Lyrics {
    val t = body.trimStart('\uFEFF').trimStart()
    val structured = when {
        t.startsWith("{") -> plexJson(t)
        t.startsWith("<") -> plexXml(t)
        else -> null
    }
    return structured ?: parseLrc(t)
}

private fun joinSpans(spans: List<String>): String = spans.fold("") { line, span ->
    val gap = line.isNotEmpty() && span.isNotEmpty() && !line.last().isWhitespace() && !span.first().isWhitespace()
    if (gap) "$line $span" else line + span
}.trim()

private fun plexJson(text: String): Lyrics? {
    val root = try {
        json.parseToJsonElement(text)
    } catch (e: IllegalArgumentException) {
        return null
    }
    val lyrics = root["MediaContainer"]["Lyrics"]
    val lines = (if (lyrics is JsonArray) lyrics.at(0) else lyrics)["Line"] as? JsonArray ?: return null
    val out = lines.map { l ->
        val words = (l["Span"] as? JsonArray)?.let { spans -> joinSpans(spans.map { it["text"].text }) } ?: l["text"].text.trim()
        LyricLine(l["startOffset"].number?.toLong(), words)
    }
    return finish(out, out.any { it.ms != null })
}

private val XML_LINE = Regex("""<Line(\s[^>]*?)?(/>|>(.*?)</Line>)""", RegexOption.DOT_MATCHES_ALL)
private val XML_SPAN = Regex("""<Span(\s[^>]*)?>""")

private fun plexXml(text: String): Lyrics? {
    val out = XML_LINE.findAll(text).map { m ->
        val head = m.groupValues[1]
        val spans = XML_SPAN.findAll(m.groupValues[3]).map { attribute(it.groupValues[1], "text") }.toList()
        LyricLine(attribute(head, "startOffset").toLongOrNull(), joinSpans(spans).ifEmpty { attribute(head, "text").trim() })
    }.toList()
    return if (out.isEmpty()) null else finish(out, out.any { it.ms != null })
}

private fun attribute(head: String, name: String): String {
    val m = Regex("""\s$name\s*=\s*("([^"]*)"|'([^']*)')""").find(head) ?: return ""
    return unescape(m.groupValues[2] + m.groupValues[3])
}

private val ENTITY = Regex("""&(#[xX][0-9a-fA-F]{1,6}|#\d{1,7}|amp|lt|gt|quot|apos);""")

private fun unescape(s: String): String = ENTITY.replace(s) { m ->
    val e = m.groupValues[1]
    when (e) {
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "apos" -> "'"
        else -> {
            val code = if (e[1] == 'x' || e[1] == 'X') e.drop(2).toInt(16) else e.drop(1).toInt()
            if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else m.value
        }
    }
}

private val TIME = Regex("""(?:(\d+):)?(\d+):(\d+)(?:\.(\d*))?""")
private val TIME_COLONS = Regex("""(\d+):(\d+):(\d+)""")

/** `mm:ss`, `mm:ss.xx`, `mm:ss:xx` (hundredths) or `h:mm:ss.xx`, in milliseconds. */
internal fun lrcTime(tag: String): Long? {
    val t = tag.trim()
    fun fraction(f: String) = f.take(3).padEnd(3, '0').toLong()
    fun total(h: String, m: String, s: String, f: String): Long? {
        val (hh, mm, ss) = listOf(h.ifEmpty { "0" }, m, s).map { it.toIntOrNull()?.toLong() ?: return null }
        return ((hh * 60 + mm) * 60 + ss) * 1000 + fraction(f)
    }
    TIME_COLONS.matchEntire(t)?.destructured?.let { (m, s, f) -> return total("", m, s, f) }
    return TIME.matchEntire(t)?.destructured?.let { (h, m, s, f) -> total(h, m, s, f) }
}

private val TAG = Regex("""^\[([^\]]*)]\s*""")
private val WORD_TIME = Regex("""<([^<>]*)>""")

/** LRC lyrics (`[mm:ss.xx]words`, with tags such as `[ar:…]` and `[offset:…]`), or plain text. */
internal fun parseLrc(text: String): Lyrics {
    val timed = ArrayList<LyricLine>()
    val plain = ArrayList<LyricLine>()
    var offset = 0L
    for (raw in text.trimStart('\uFEFF').lines()) {
        var rest = raw.trim()
        val times = ArrayList<Long>()
        var tagged = false
        // A line such as "[Chorus]" is words, not a tag.
        while (true) {
            val m = TAG.find(rest) ?: break
            val tag = m.groupValues[1]
            val ms = lrcTime(tag)
            val name = tag.substringBefore(':', "")
            if (ms != null) {
                times += ms
            } else if (name.isNotEmpty() && name.all { it in 'a'..'z' || it in 'A'..'Z' }) {
                if (name.equals("offset", true)) offset = tag.substringAfter(':').trim().removePrefix("+").toLongOrNull() ?: 0
                tagged = true
            } else {
                break
            }
            rest = rest.substring(m.range.last + 1)
        }
        // (enhanced LRC times each word too)
        val words = WORD_TIME.replace(rest) { if (lrcTime(it.groupValues[1]) != null) "" else it.value }.trim()
        if (times.isNotEmpty()) times.mapTo(timed) { LyricLine(it, words) } else if (!(tagged && words.isEmpty())) plain += LyricLine(null, words)
    }
    if (timed.isEmpty()) return finish(plain, false)
    // [offset:+n] shows every line n ms sooner.
    return finish(timed.map { it.copy(ms = maxOf(0, it.ms!! - offset)) }, true)
}

/** Puts synced lines in time order, and leaves no break at the start and no two in a row. */
internal fun finish(lines: List<LyricLine>, timed: Boolean): Lyrics {
    val synced = timed && lines.any { (it.ms ?: 0) > 0 }
    val sorted = if (synced) lines.filter { it.ms != null }.sortedBy { it.ms } else lines.map { it.copy(ms = null) }
    val out = ArrayList<LyricLine>()
    for (l in sorted) if (l.text.isNotEmpty() || out.lastOrNull()?.text?.isNotEmpty() == true) out += l
    if (!synced) while (out.lastOrNull()?.text?.isEmpty() == true) out.removeAt(out.lastIndex)
    return Lyrics(if (out.all { it.text.isEmpty() }) emptyList() else out, synced)
}
