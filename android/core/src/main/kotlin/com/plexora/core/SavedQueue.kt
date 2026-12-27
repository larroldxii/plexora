package com.plexora.core

import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/** The queue as it was left, for the next start. */
class SavedQueue(private val file: File) {
    @Serializable
    private data class Kept(val queue: Queue, val positionMs: Long)

    fun read(): Pair<Queue, Long>? =
        try {
            json.decodeFromString<Kept>(file.readText()).takeIf { it.queue.current != null }?.let { it.queue to it.positionMs }
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }

    fun write(queue: Queue, positionMs: Long) {
        try {
            writeAtomic(file, json.encodeToString(Kept.serializer(), Kept(queue, positionMs)))
        } catch (e: IOException) {
            // Out of space, say: the queue still plays, it just isn't kept.
        }
    }
}
