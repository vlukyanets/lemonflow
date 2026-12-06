package io.github.vlukyanets.lemonflow.domain.catalog

/** A piece of text to show for a search hit, with the [hits] (ranges in [text]) to highlight. */
data class Snippet(val text: String, val hits: List<IntRange>)

/**
 * CAT-9: text search over the catalog. A query is words in any order; a thing matches when every
 * word is in at least one of its texts. Case is ignored, and so is the difference between
 * "ё" and "е".
 */
object TextSearch {

    /** The query's words, without blanks and repeats. */
    fun words(query: String): List<String> =
        query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.distinctBy { normalize(it).lowercase() }

    /** Whether every word is in one of [texts] at least; no words match nothing. */
    fun matches(words: List<String>, vararg texts: String?): Boolean =
        words.isNotEmpty() && words.all { word -> texts.any { it != null && find(it, word, 0) >= 0 } }

    /** Whether any word is in [text]. */
    fun contains(text: String?, words: List<String>): Boolean = text != null && words.any { find(text, it, 0) >= 0 }

    /** [text] whole, on one line, with every word's occurrences marked. */
    fun highlight(text: String, words: List<String>): Snippet {
        val line = oneLine(text)
        return Snippet(line, hitsIn(line, words))
    }

    /**
     * Up to [length] characters of [text] around its first hit, on one line, with "…" where it
     * was cut; null when no word is in it.
     */
    fun snippet(text: String, words: List<String>, length: Int = 80): Snippet? {
        val line = oneLine(text)
        val first = hitsIn(line, words).minByOrNull { it.first } ?: return null
        if (line.length <= length) return Snippet(line, hitsIn(line, words))
        // The hit a third of the way in: a little of what leads up to it, more of what follows.
        val start = (first.first - length / 3).coerceIn(0, line.length - length)
        val end = start + length
        val head = if (start > 0) ELLIPSIS else ""
        val tail = if (end < line.length) ELLIPSIS else ""
        val cut = head + line.substring(start, end).trim() + tail
        return Snippet(cut, hitsIn(cut, words))
    }

    private fun hitsIn(text: String, words: List<String>): List<IntRange> {
        val ranges = words.flatMap { word ->
            generateSequence(find(text, word, 0)) { at -> find(text, word, at + word.length) }
                .takeWhile { it >= 0 }
                .map { it until it + word.length }
                .toList()
        }.sortedBy { it.first }
        // Overlapping hits ("ann" and "anna") make one range.
        return ranges.fold(mutableListOf()) { merged, range ->
            val last = merged.lastOrNull()
            if (last != null && range.first <= last.last + 1) {
                merged[merged.lastIndex] = last.first..maxOf(last.last, range.last)
            } else {
                merged += range
            }
            merged
        }
    }

    /** Index of [word] in [text] from [from], ignoring case and ё/е; both keep their lengths. */
    private fun find(text: String, word: String, from: Int): Int =
        normalize(text).indexOf(normalize(word), from, ignoreCase = true)

    private fun normalize(text: String): String = text.replace('ё', 'е').replace('Ё', 'Е')

    private fun oneLine(text: String): String = text.trim().replace(Regex("\\s+"), " ")

    private const val ELLIPSIS = "…"
}
