package io.github.vlukyanets.lemonflow.domain.attach

import java.net.IDN
import java.net.URI
import java.net.URISyntaxException

/** What an attachment holds (spec: Attachments); decides how it is shown. */
enum class AttachmentKind { TEXT, LINK, IMAGE, VIDEO, DOCUMENT }

/** A web address in a text: characters [start] until [end], and the [url] to open. */
data class FoundLink(val start: Int, val end: Int, val url: String)

object Attachments {
    /** The longest name made from a text's first line. */
    const val MAX_TITLE = 60

    /** A file's kind from its MIME type; anything not a picture or a video is a document. */
    fun kindOf(mime: String?): AttachmentKind = when {
        mime == null -> AttachmentKind.DOCUMENT
        mime.startsWith("image/", ignoreCase = true) -> AttachmentKind.IMAGE
        mime.startsWith("video/", ignoreCase = true) -> AttachmentKind.VIDEO
        else -> AttachmentKind.DOCUMENT
    }

    /** A host name (letters of any script, so "пример.рф"), then a port and the rest, if any. */
    private val BARE_HOST = Regex(
        """^((?:[\p{L}\p{N}](?:[\p{L}\p{N}-]*[\p{L}\p{N}])?\.)+(?:\p{L}{2,}|xn--[a-z0-9-]+))(:\d{1,5})?([/?#]\S*)?$""",
        RegexOption.IGNORE_CASE,
    )

    /** "scheme://", the authority, then the path, query and fragment. */
    private val PARTS = Regex("""^(https?://)([^/?#]*)(.*)$""", RegexOption.IGNORE_CASE)

    /**
     * The link [text] is, when the whole text (trimmed) is one web address: "https://..." or
     * "http://..." as typed, and a bare address with "https://" put in front. A bare name alone
     * ("report.pdf", "README.md") reads as a file name, so a bare address needs "www.", a port
     * or a path ("example.com/page"). Null for anything else, which is kept as text.
     */
    fun linkOf(text: String): String? {
        val value = text.trim()
        if (value.isEmpty() || value.any(Char::isWhitespace)) return null
        val lower = value.lowercase()
        val link = when {
            lower.startsWith("https://") || lower.startsWith("http://") -> value
            else -> {
                val bare = BARE_HOST.matchEntire(value) ?: return null
                val (host, port, rest) = bare.destructured
                if (!host.startsWith("www.", ignoreCase = true) && port.isEmpty() && rest.isEmpty()) return null
                "https://$value"
            }
        }
        return if (hasHost(link)) link else null
    }

    /**
     * Whether [link] names a host. java.net.URI takes no letters but ASCII in a host name, so an
     * internationalised one ("пример.рф") is checked in its ASCII form ("xn--e1afmkfd.xn--p1ai").
     */
    private fun hasHost(link: String): Boolean {
        val (scheme, authority, rest) = PARTS.matchEntire(link)?.destructured ?: return false
        val user = authority.substringBeforeLast('@', "").let { if (it.isEmpty()) "" else "$it@" }
        val hostPort = authority.substringAfterLast('@')
        val host = if (hostPort.startsWith('[')) hostPort.substringBefore(']') + "]" else hostPort.substringBefore(':')
        val port = hostPort.substring(host.length)
        return try {
            val ascii = if (host.all { it.code < 128 }) host else IDN.toASCII(host)
            !URI("$scheme$user$ascii$port$rest").host.isNullOrEmpty()
        } catch (_: URISyntaxException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private val IN_TEXT = Regex("""(?:https?://|www\.)[^\s<>"]+""", RegexOption.IGNORE_CASE)

    /** Punctuation that ends a sentence rather than an address. */
    private const val TRAILING = ".,;:!?'\"]}"

    /**
     * The web addresses in a text, to underline and open: "https://..." and "http://..." as typed,
     * and "www...." with "https://" put in front. Punctuation right after an address is left out,
     * and so is a closing parenthesis the address didn't open. Other bare names ("notes.md") are not
     * links here: in running text they are more often file names than sites.
     */
    fun linksIn(text: String): List<FoundLink> = IN_TEXT.findAll(text).mapNotNull { match ->
        val start = match.range.first
        // Inside a word ("awww.") is not an address.
        if (start > 0 && text[start - 1].isLetterOrDigit()) return@mapNotNull null
        var end = match.range.last + 1
        while (end > start) {
            val last = text[end - 1]
            val unopened = last == ')' && text.substring(start, end).let { it.count { c -> c == ')' } > it.count { c -> c == '(' } }
            if (last in TRAILING || unopened) end-- else break
        }
        linkOf(text.substring(start, end))?.let { FoundLink(start, end, it) }
    }.toList()

    /** A name for a text or link with none given: the first non-blank line, cut at [MAX_TITLE]. */
    fun titleOf(text: String): String {
        val line = text.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty()
        return if (line.length <= MAX_TITLE) line else line.take(MAX_TITLE - 1).trimEnd() + "\u2026"
    }
}
