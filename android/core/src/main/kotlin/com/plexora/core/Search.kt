package com.plexora.core

import java.text.Normalizer

/**
 * What's typed in a search box, to look for in names: each of its words, in any order. Accents, capitals and punctuation
 * don't matter ("beyonce", "acdc"). With [typos], a word may be a letter or two off. (finder in ui/js/01-base.js)
 */
class Search(typed: String, val typos: Boolean = false) {
    private val raw = typed.trim().lowercase()
    private val plain = plainWords(typed)
    private val words = plain.split(' ').filter { it.isNotEmpty() }.distinct()

    /** The words of names seen so far, and whether they're nearly the one looked for: names share most of theirs. */
    private val near = words.associateWith { HashMap<String, Boolean>() }

    /** Whether all of it is in [name], which can be several: a song's title, artist and album. */
    fun finds(name: String): Boolean {
        if (words.isEmpty()) return raw in name.lowercase() // (nothing typed, or only signs: "!!!")
        val text = plainWords(name)
        return words.all { w -> w in text || joined(w, text) || (typos && w.length >= 4 && text.split(' ').any { near(w, it) }) }
    }

    /** How well [name] fits, best first: the very name, one that starts with it, one with words that do, one that has it all, and any other. */
    fun rank(name: String): Int {
        val text = plainWords(name).ifEmpty { name.trim().lowercase() }
        val want = plain.ifEmpty { raw }
        return when {
            text == want -> 0
            text.startsWith(want) -> 1
            !finds(name) -> 4
            words.all { " $it" in " $text" } -> 2
            else -> 3
        }
    }

    private fun near(w: String, t: String) = near.getValue(w).getOrPut(t) { t.length >= 3 && offBy(w, t) <= if (w.length >= 8) 2 else 1 }

    companion object {
        /** Finds as typed when that finds anything (as [any] tells), or else with typos. */
        fun best(typed: String, any: (Search) -> Boolean): Search = Search(typed).takeIf(any) ?: Search(typed, typos = true)
    }
}

/** Those with [typed] in their name, in the order they're in: nearly so, when none has it as it's typed. All of them for nothing typed. */
fun <T> List<T>.matching(typed: String, name: (T) -> String): List<T> {
    if (typed.isBlank()) return this
    val exact = Search(typed).let { s -> filter { s.finds(name(it)) } }
    return exact.ifEmpty { Search(typed, typos = true).let { s -> filter { s.finds(name(it)) } } }
}

/** What a song is found by. */
val Track.names: String get() = "$title $artist $album"

private val marks = Regex("\\p{Mn}+")

/** Letters that aren't another one with an accent on it. */
private val letters = mapOf('ø' to "o", 'æ' to "ae", 'œ' to "oe", 'ß' to "ss", 'ł' to "l", 'đ' to "d", 'ð' to "d", 'þ' to "th", 'ı' to "i")

/** A name's words, small, without accents and signs: "Beyoncé" is "beyonce", "Don't" is "dont" and "A\$AP" is "asap". */
internal fun plainWords(s: String): String {
    val t = (if (s.all { it.code < 128 }) s else Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "")).lowercase()
    return buildString(t.length) {
        for ((i, c) in t.withIndex()) {
            val inside = i > 0 && i < t.length - 1 && t[i - 1].isLetterOrDigit() && t[i + 1].isLetterOrDigit()
            when {
                c in 'a'..'z' || c in '0'..'9' -> append(c)
                c in letters -> append(letters[c])
                c.isLetterOrDigit() || c.isSurrogate() -> append(c)
                c == '\'' || c == '’' || c == '‘' || c == '`' -> {}
                c == '$' && inside -> append('s')
                c == '!' && inside -> append('i')
                else -> {
                    if (isNotEmpty() && last() != ' ') append(' ')
                    if (c == '&') append("and ")
                }
            }
        }
        while (isNotEmpty() && last() == ' ') deleteAt(length - 1)
    }
}

/** Whether [w] is two or more whole words of [text] written as one: "acdc" for "ac dc". */
private fun joined(w: String, text: String): Boolean {
    if (w.length < 3) return false
    for (from in text.indices) {
        if (from > 0 && text[from - 1] != ' ') continue
        var at = from
        var n = 0
        while (at < text.length && n < w.length) {
            if (text[at] == w[n]) n++ else if (text[at] != ' ') break
            at++
        }
        if (n == w.length && (at == text.length || text[at] == ' ')) return true
    }
    return false
}

/** How many letters are wrong, missing, too many or swapped in [w], as the start of [t]. */
private fun offBy(w: String, t: String): Int {
    var older = IntArray(t.length + 1)
    var old = IntArray(t.length + 1) { it }
    for (i in 1..w.length) {
        val now = IntArray(t.length + 1)
        now[0] = i
        for (j in 1..t.length) {
            now[j] = minOf(old[j] + 1, now[j - 1] + 1, old[j - 1] + if (w[i - 1] == t[j - 1]) 0 else 1)
            if (i > 1 && j > 1 && w[i - 1] == t[j - 2] && w[i - 2] == t[j - 1]) now[j] = minOf(now[j], older[j - 2] + 1)
        }
        older = old
        old = now
    }
    return old.min()
}
