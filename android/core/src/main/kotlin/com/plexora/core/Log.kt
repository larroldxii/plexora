package com.plexora.core

import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * What went wrong, kept in plexora.log for Settings → Diagnostics (two files of at most 256 KB, the
 * older one as plexora.log.1). Sign-ins ([secrets]) and the server's address never get into it.
 */
class Log(private val file: File, private val now: () -> Instant = Instant::now, private val secrets: () -> List<String>) {
    private val old = File("${file.path}.1")
    private var last = ""
    private var again = 0

    @Synchronized
    fun add(where: String, what: String) {
        val line = scrub("$where: ${what.trim()}", secrets())
        // (the same thing over and over, such as while offline, is one line and how often)
        if (line == last) {
            again++
            return
        }
        val text = (if (again > 0) "${stamp()} (that came $again more ${if (again == 1) "time" else "times"})\n" else "") + "${stamp()} $line\n"
        last = line
        again = 0
        try {
            if (file.length() > MOST) file.renameTo(old)
            file.absoluteFile.parentFile?.mkdirs()
            file.appendText(text)
        } catch (e: IOException) {
            // (a full phone: nothing to write it to)
        }
    }

    /** The last [lines] lines, newest last. */
    @Synchronized
    fun recent(lines: Int): String = listOf(old, file).flatMap {
        try {
            it.readLines()
        } catch (e: IOException) {
            emptyList()
        }
    }.takeLast(lines).joinToString("\n")

    /** What to send when something's wrong: [facts] about the app, and the log. */
    fun diagnostics(facts: List<String>): String =
        scrub((facts + listOf("Copied ${stamp()} UTC", "", "Recent log (newest last):", recent(200).ifEmpty { "(nothing logged)" })).joinToString("\n"), secrets())

    private fun stamp() = STAMP.format(now().atOffset(ZoneOffset.UTC))

    companion object {
        private const val MOST = 256 * 1024L
        private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        private val TOKEN = Regex("""(X-Plex-Token=)[^&"')\s]+""", RegexOption.IGNORE_CASE)
        private val HOST = Regex("""[\w.-]+\.plex\.direct|\b\d{1,3}(\.\d{1,3}){3}\b""")

        /** [text] without sign-ins and addresses. */
        fun scrub(text: String, secrets: List<String>): String {
            var t = text
            for (s in secrets) if (s.length >= 8) t = t.replace(s, "[sign-in]")
            return t.replace(TOKEN, "$1[sign-in]").replace(HOST, "[address]")
        }
    }
}
