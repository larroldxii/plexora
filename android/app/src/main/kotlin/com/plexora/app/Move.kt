package com.plexora.app

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.core.content.edit
import com.plexora.core.SettingsStore
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

// Up to 0.5 the app's id was com.musichub.app. Android takes a new id for another app, which can't see
// the old one's files. So the old app's last version hands them over (HandOver), and the new one copies
// them at its first start (Move, MoveActivity).

const val OLD_ID = "com.musichub.app"

private const val RELEASES = "https://github.com/larroldxii/plexora/releases/download/v${BuildConfig.VERSION_NAME}/Plexora-${BuildConfig.VERSION_NAME}"

/** This version of the new app, and of the one under the old id. */
const val NEW_APK = "$RELEASES.apk"
const val OLD_APK = "$RELEASES-old-android.apk"

private const val SETTINGS = "files/settings.json"
private const val DOWNLOADS = "files/downloads/"

/** The small choices Android keeps for the app that go along. */
private val PREFS = listOf("plexora", "downloads", "menus", "hints").map { "shared_prefs/$it.xml" }

/**
 * The old app's side: its files, for an app signed with the same key and no other. The sign-ins are
 * sealed with a key that never leaves this app, so the settings go with them open, and never by a file.
 */
class HandOver : ContentProvider() {
    private val app get() = context!!.applicationContext as PlexoraApp

    override fun onCreate() = true

    private fun check() {
        if (context!!.packageManager.checkSignatures(android.os.Process.myUid(), Binder.getCallingUid()) != PackageManager.SIGNATURE_MATCH) throw SecurityException("Not for this app")
    }

    /** [READY] is false until this app has been opened, and has taken over all there was from the Tauri app. */
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        check()
        if (method != ASK) return null
        val settings = File(app.dataDir, SETTINGS)
        val ready = settings.isFile && !OldApp(app).waiting && !File(app.dataDir, "offline.json").exists()
        return Bundle().apply {
            putBoolean(READY, ready)
            if (ready) putString(GIVEN, SettingsStore(settings, app.box).handOver())
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        check()
        if (mode != "r") throw SecurityException("Only to read")
        val file = when (val path = uri.getQueryParameter(PATH)) {
            null -> File(app.cacheDir, "handover").apply { writeText(files().joinToString("") { "${it.length()} ${it.relativeTo(app.dataDir).path}\n" }) }
            else -> File(app.dataDir, path).canonicalFile.also { if (!allowed(it)) throw FileNotFoundException(path) }
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun files() = app.filesDir.walk().filter { it.isFile && allowed(it) && it.extension != "tmp" && it.extension != "part" } + PREFS.map { File(app.dataDir, it) }.filter { it.isFile }

    private fun allowed(f: File): Boolean {
        val path = f.canonicalFile.relativeToOrNull(app.dataDir.canonicalFile)?.path ?: return false
        // (profileInstalled is Android's note about this app's own code)
        return path in PREFS || path.startsWith("files/") && !path.startsWith(SETTINGS) && path != "files/profileInstalled"
    }

    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?) = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        const val ASK = "ask"
        const val READY = "ready"
        const val GIVEN = "settings"
        const val PATH = "path"
    }
}

/** The new app's side. Everything is copied beside the app's own files first, and put in their place at the next start: stopped halfway, nothing is lost or mixed. */
class Move(private val app: PlexoraApp, private val from: Uri = Uri.parse("content://$OLD_ID.handover")) {
    internal class Piece(val path: String, val size: Long)

    /** What the old app has: [music] is the size of its downloads, [all] of everything. */
    class Found internal constructor(internal val settings: String, internal val files: List<Piece>) {
        val all = files.sumOf { it.size }
        val music = files.filter { it.path.startsWith(DOWNLOADS) }.sumOf { it.size }
        /** How many songs are downloaded. */
        val songs = files.count { it.path.startsWith(DOWNLOADS) && !it.path.endsWith(".json") }
    }

    private val staged = File(app.dataDir, STAGED)

    /** What there is to copy. Null when the old app isn't ready to give it: it's an older version, or wasn't opened since its update. */
    fun look(): Found? {
        val told = try {
            app.contentResolver.call(from, HandOver.ASK, null, null)
        } catch (e: IllegalArgumentException) {
            null // (that version has nothing to ask)
        } catch (e: SecurityException) {
            null
        }
        if (told?.getBoolean(HandOver.READY) != true) return null
        val list = open(from).use { it.reader().readLines() }
        return Found(told.getString(HandOver.GIVEN).orEmpty(), list.map { Piece(it.substringAfter(' '), it.substringBefore(' ').toLong()) })
    }

    private fun open(uri: Uri) = try {
        app.contentResolver.openInputStream(uri)
    } catch (e: SecurityException) {
        null
    } ?: throw IOException("The old Plexora doesn't answer.")

    /** Whether there's room for a copy, with some to spare. What was copied already, before it was stopped, isn't needed twice. */
    fun fits(found: Found, music: Boolean): Boolean {
        val here = staged.walk().filter { it.isFile }.sumOf { it.length() }
        return app.dataDir.usableSpace > wanted(found, music).sumOf { it.size } - here + SPARE
    }

    private fun wanted(found: Found, music: Boolean) = found.files.filter { music || !it.path.startsWith(DOWNLOADS) }

    /** Copies it all, telling [progress] how many bytes are here. The songs that are here from a try before stay. */
    fun copy(found: Found, music: Boolean, progress: (Long) -> Unit) {
        File(staged, MARK).delete()
        val files = wanted(found, music)
        val root = staged.canonicalPath + File.separator
        val kept = files.mapTo(HashSet()) { it.path }
        staged.walkBottomUp().filter { it.isFile && it.relativeTo(staged).path !in kept }.forEach { it.delete() }
        var done = 0L
        for (f in files) {
            val to = File(staged, f.path)
            if (!to.canonicalPath.startsWith(root)) throw IOException("${f.path} can't be copied.")
            // (a song's file never changes; the small files may have)
            if (!(f.path.startsWith(DOWNLOADS) && to.extension != "json" && to.length() == f.size)) {
                to.parentFile!!.mkdirs()
                val part = File(to.path + ".tmp")
                try {
                    open(from.buildUpon().appendQueryParameter(HandOver.PATH, f.path).build()).use { i -> part.outputStream().use { o ->
                        val buffer = ByteArray(1 shl 16)
                        while (true) {
                            val n = i.read(buffer)
                            if (n < 0) break
                            o.write(buffer, 0, n)
                            done += n
                            progress(done)
                        }
                    } }
                } catch (e: FileNotFoundException) {
                    part.delete()
                    continue // (deleted meanwhile, in the old app)
                }
                // (songs stopped short would look downloaded)
                if (f.path.startsWith(DOWNLOADS) && to.extension != "json" && part.length() != f.size) throw IOException("A song couldn't be copied whole.")
                if (!part.renameTo(to)) throw IOException("${to.name} couldn't be saved.")
            } else {
                done += f.size
                progress(done)
            }
        }
        SettingsStore(File(staged, SETTINGS), app.box, found.settings)
        File(staged, MARK).writeText("")
    }

    /** Never asks again: everything was left behind. */
    fun skip() {
        staged.deleteRecursively()
        prefs(app).edit(commit = true) { putBoolean(DONE, true) }
    }

    companion object {
        private const val STAGED = "moving"
        private const val MARK = "whole"
        private const val DONE = "done"
        private const val TELL = "tell"
        private const val SPARE = 200_000_000L

        private fun prefs(c: Context) = c.getSharedPreferences("move", Context.MODE_PRIVATE)

        /** Whether [id]'s app is on this phone. */
        fun has(c: Context, id: String) = try {
            c.packageManager.getPackageInfo(id, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }

        /** Everything was copied, and the old app is still to be removed. */
        fun moved(c: Context) = prefs(c).getBoolean(TELL, false)

        fun told(c: Context) = prefs(c).edit { remove(TELL) }

        /** Whether there's something to ask or tell before the app opens. */
        fun wanted(c: Context) = has(c, OLD_ID) && (moved(c) || !prefs(c).getBoolean(DONE, false))

        /** Puts what was copied in its place. Called as the app starts, before it has read a file. */
        fun finish(app: Application) {
            val staged = File(app.dataDir, STAGED)
            if (!File(staged, MARK).exists()) return
            // (stopped halfway, the rest follows at the next start: the mark goes last)
            staged.walk().filter { it.isFile && it != File(staged, MARK) }.toList().forEach { f ->
                val to = File(app.dataDir, f.relativeTo(staged).path)
                to.parentFile!!.mkdirs()
                f.renameTo(to)
            }
            // What Android allowed the old app, this one has to ask for itself.
            app.getSharedPreferences("plexora", Context.MODE_PRIVATE).edit(commit = true) {
                remove("home_network_intro")
                remove("home_network_asked")
            }
            prefs(app).edit(commit = true) {
                putBoolean(DONE, true)
                putBoolean(TELL, true)
            }
            staged.deleteRecursively()
        }
    }
}
