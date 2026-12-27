package com.plexora.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.io.IOException

/** A published version: what's new in it, and where it's downloaded. */
data class Release(val version: String, val notes: String, val page: String, /** The APK ("": see the page). */ val download: String)

/** Whether [latest] ("v0.4.61") is a newer version than [current]. */
internal fun isNewer(latest: String, current: String): Boolean {
    fun parts(v: String) = v.trim().trimStart('v', 'V').split('.', '-', '+').take(3).map { it.toLongOrNull() ?: 0 }.let { it + List(3 - it.size) { 0L } }
    return parts(latest).zip(parts(current)).firstOrNull { (a, b) -> a != b }?.let { (a, b) -> a > b } ?: false
}

/** Looks on Plexora's GitHub page for newer versions, once a day unless that's turned off. */
class Updates(
    private val online: Online,
    private val file: File,
    private val current: String,
    /** The app under the id it had up to 0.5: its updates are the APKs whose names end the way they did then. */
    private val old: Boolean = false,
) {
    @Serializable
    private data class Kept(val auto: Boolean = true, /** When it last looked (ms). */ val last: Long = 0, /** The version whose news was shown. */ val seen: String = "")

    private var kept = try {
        json.decodeFromString<Kept>(file.readText())
    } catch (e: IOException) {
        Kept()
    } catch (e: IllegalArgumentException) {
        Kept()
    }

    @Synchronized
    private fun keep(change: (Kept) -> Kept) {
        kept = change(kept)
        writeAtomic(file, json.encodeToString(Kept.serializer(), kept))
    }

    var auto: Boolean
        get() = kept.auto
        set(on) = keep { it.copy(auto = on) }

    private fun release(at: String): Release {
        val v: JsonElement = online.json("GitHub", "https://api.github.com/repos/larroldxii/plexora/releases/$at")
        val version = v["tag_name"].text.trimStart('v', 'V').ifEmpty { throw PlexException("GitHub sent something that couldn't be read.") }
        val apk = v["assets"].items.find { it["name"].text.lowercase().run { endsWith(".apk") && endsWith("-android.apk") == old } }
        return Release(version, v["body"].text.trim(), v["html_url"].text, apk["browser_download_url"].text)
    }

    /** The newest version, or null when this is it. */
    fun look(now: Long = System.currentTimeMillis()): Release? {
        val r = release("latest")
        keep { it.copy(last = now) }
        return r.takeIf { isNewer(it.version, current) }
    }

    /** The same, when it's time to look again. */
    fun lookDaily(now: Long = System.currentTimeMillis()): Release? =
        if (!kept.auto || now - kept.last in 0 until DAY) null else look(now)

    /** What's new in this version ("": it has no notes). */
    fun notes(): String = try {
        release("tags/v$current").notes
    } catch (e: NotThereException) {
        ""
    }

    /** What's new, once after each update; null when it was shown, or this is a [fresh] install. */
    fun news(fresh: Boolean): String? {
        if (kept.seen == current) return null
        val notes = if (kept.seen.isEmpty() && fresh) "" else notes()
        keep { it.copy(seen = current) }
        return notes.ifEmpty { null }
    }

    private companion object {
        const val DAY = 20 * 3600_000L
    }
}
