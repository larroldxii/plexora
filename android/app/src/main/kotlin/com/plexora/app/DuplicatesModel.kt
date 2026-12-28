package com.plexora.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.plexora.app.ui.count
import com.plexora.app.ui.size
import com.plexora.core.CopyId
import com.plexora.core.Deleted
import com.plexora.core.Duplicate
import com.plexora.core.FoundDuplicates
import com.plexora.core.SongCopy
import java.io.IOException

/** What the Duplicates page has found and what's to be deleted. It's kept, and deleting goes on, while another page is open. */
class DuplicatesModel(private val model: AppModel) {
    data class Busy(val done: Int, val total: Int, val stopping: Boolean = false)

    /** null: not looked for yet. */
    var found by mutableStateOf<Load<FoundDuplicates>?>(null)
        private set

    /** The copies to delete. One of each song never is. */
    var out by mutableStateOf<Set<CopyId>>(emptySet())
        private set

    /** While they're being deleted. */
    var busy by mutableStateOf<Busy?>(null)
        private set

    /** The server and library they were looked for in. */
    private var of = ""

    private val songs get() = (found as? Load.Ready)?.value?.songs.orEmpty()
    val marked: List<SongCopy> get() = songs.flatMap { d -> d.copies.filter { it.id in out } }

    /** The page opens: it looks for them unless it has in this library. */
    fun open() {
        if (busy == null && (found == null || of != here())) look()
    }

    private fun here() = model.parts.settings.plex.let { "${it.serverId}|${it.base}|${it.sectionKey}" }

    fun search() {
        if (busy == null && found !is Load.Loading) look()
    }

    private fun look() {
        val from = here()
        of = from
        found = Load.Loading
        out = emptySet()
        model.act {
            val now = try {
                Load.Ready(model.io { model.parts.duplicates.find() })
            } catch (e: IOException) {
                Load.Failed(e.message.orEmpty())
            }
            // (not when another library was picked meanwhile)
            if (of == from) found = now
        }
    }

    fun keepAll() {
        if (busy == null) out = emptySet()
    }

    fun keepTop(list: List<Duplicate>) {
        if (busy != null) return
        out = out - list.map { it.copies[0].id }.toSet() + list.flatMap { d -> d.copies.drop(1).map { it.id } }
    }

    /** Sets a copy to be deleted, or kept. */
    fun mark(d: Duplicate, c: SongCopy, delete: Boolean) {
        if (busy != null) return
        if (!delete) {
            out = out - c.id
            return
        }
        val others = d.copies.map { it.id } - c.id
        // The last one kept: of two, the other stays instead.
        if (others.all { it in out }) {
            if (others.size > 1) return model.say("One copy has to stay. Set another one to Keep first.")
            out = out - others.toSet()
        }
        out = out + c.id
    }

    /** Keeps all the copies of a song for good (it's not brought up again), or brings it up again. */
    fun keepBoth(d: Duplicate, keep: Boolean) {
        val f = (found as? Load.Ready)?.value ?: return
        if (busy != null || d !in (if (keep) f.songs else f.kept)) return
        val from = of
        out = out - d.copies.map { it.id }.toSet()
        move(d, keep)
        model.act {
            try {
                model.io { model.parts.duplicates.keep(d, keep) }
            } catch (e: IOException) {
                if (of == from) move(d, !keep)
                return@act model.say("Couldn't save that. ${e.message.orEmpty()}")
            }
            if (keep) model.say("Kept. \"${d.title}\" won't come up again.") { keepBoth(d, false) }
        }
    }

    private fun move(d: Duplicate, keep: Boolean) {
        val f = (found as? Load.Ready)?.value ?: return
        fun List<Duplicate>.with() = (this - d + d).sortedWith(compareBy({ it.artist.lowercase() }, { it.title.lowercase() }))
        found = Load.Ready(if (keep) f.copy(songs = f.songs - d, kept = f.kept.with()) else f.copy(songs = f.songs.with(), kept = f.kept - d))
    }

    fun stop() {
        busy = busy?.copy(stopping = true)
    }

    /** Deletes them a song at a time, so that it can be stopped. */
    fun delete() {
        val todo = songs.map { d -> d.copies.partition { it.id !in out } }.filter { (keep, delete) -> keep.isNotEmpty() && delete.isNotEmpty() }
        if (busy != null || todo.isEmpty()) return
        busy = Busy(0, todo.sumOf { it.second.size })
        model.act {
            val gone = HashSet<CopyId>()
            var error = ""
            var stopped = false
            var refused = false
            var lists = 0
            try {
                var failed = 0
                // (first, so that nothing goes when the playlists can't be read)
                val inLists = model.io { model.parts.duplicates.playlists() }
                for ((keep, delete) in todo) {
                    if (busy?.stopping == true) {
                        stopped = true
                        break
                    }
                    val r = try {
                        model.io { model.parts.duplicates.delete(keep.map { it.id }, delete.map { it.id }, inLists) }
                    } catch (e: IOException) {
                        Deleted(emptyList(), e.message.orEmpty().ifEmpty { "That didn't work." })
                    }
                    gone += r.gone
                    lists += r.playlists
                    busy = busy?.let { it.copy(done = it.done + delete.size) }
                    if (r.error.isEmpty()) continue
                    if (error.isEmpty()) error = r.error
                    refused = r.refused
                    if (refused || ++failed > 2) break // (it won't go any better for the rest)
                }
            } finally {
                busy = null
            }
            val freed = marked.filter { it.id in gone }.sumOf { it.size }
            (found as? Load.Ready)?.value?.let { f ->
                found = Load.Ready(f.copy(songs = f.songs.map { d -> Duplicate(d.copies.filter { it.id !in gone }) }.filter { it.copies.size > 1 }, allowed = f.allowed && !refused))
            }
            out = out - gone
            val did = if (gone.isEmpty()) "Nothing was deleted." else "Deleted ${count(gone.size, "file")} (${size(freed)})." + if (lists > 0) " Your playlists have the copies you kept." else ""
            model.say(if (error.isNotEmpty()) "$did $error" else if (stopped) "$did Stopped." else did)
            if (gone.isEmpty()) return@act
            // (a song with another version left still plays)
            val left = todo.flatMap { (keep, delete) -> keep + delete }.map { it.id }.filter { it !in gone }.mapTo(HashSet()) { it.key }
            model.songsDeleted(gone.mapTo(HashSet()) { it.key } - left)
        }
    }
}
