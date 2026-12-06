package io.github.vlukyanets.lemonflow.domain.attach

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AttachmentsTest {

    @Test
    fun `a file's kind comes from its type`() {
        assertEquals(AttachmentKind.IMAGE, Attachments.kindOf("image/jpeg"))
        assertEquals(AttachmentKind.VIDEO, Attachments.kindOf("Video/MP4"))
        assertEquals(AttachmentKind.DOCUMENT, Attachments.kindOf("application/pdf"))
        assertEquals(AttachmentKind.DOCUMENT, Attachments.kindOf(null))
    }

    @Test
    fun `a whole text that is one address is a link`() {
        assertEquals("https://example.com/a?b=1", Attachments.linkOf("  https://example.com/a?b=1\n"))
        assertEquals("HTTP://Example.com", Attachments.linkOf("HTTP://Example.com"))
        assertEquals("https://docs.example.co.uk/page#x", Attachments.linkOf("docs.example.co.uk/page#x"))
        assertEquals("https://localhost.dev:8080", Attachments.linkOf("localhost.dev:8080"))
    }

    @Test
    fun `anything else stays text`() {
        assertNull(Attachments.linkOf(""))
        assertNull(Attachments.linkOf("see https://example.com"))
        assertNull(Attachments.linkOf("buy milk"))
        assertNull(Attachments.linkOf("v1.2"))
        assertNull(Attachments.linkOf("https://"))
        assertNull(Attachments.linkOf("ftp://example.com"))
    }

    @Test
    fun `a bare name alone is a file name, not a link`() {
        for (name in listOf("report.pdf", "README.md", "notes.md", "Mr.Smith", "example.com")) {
            assertNull(Attachments.linkOf(name), name)
        }
        assertEquals("https://www.example.com", Attachments.linkOf("www.example.com"))
        assertEquals("https://example.com/", Attachments.linkOf("example.com/"))
    }

    @Test
    fun `an internationalised domain is a link`() {
        assertEquals("https://пример.рф/страница", Attachments.linkOf("https://пример.рф/страница"))
        assertEquals("https://сайт.укр/", Attachments.linkOf("сайт.укр/"))
        assertEquals("https://www.пример.рф", Attachments.linkOf("www.пример.рф"))
        assertEquals("https://xn--e1afmkfd.xn--p1ai/", Attachments.linkOf("xn--e1afmkfd.xn--p1ai/"))
        assertEquals("http://user@пример.рф:8080/a", Attachments.linkOf("http://user@пример.рф:8080/a"))
        assertNull(Attachments.linkOf("файл.рф"))
    }

    @Test
    fun `an address inside a text with a non-Latin domain is found`() {
        assertEquals(listOf("https://пример.рф" to "https://пример.рф"), linked("Смотри https://пример.рф."))
    }

    private fun linked(text: String) = Attachments.linksIn(text).map { text.substring(it.start, it.end) to it.url }

    @Test
    fun `addresses inside a text are found`() {
        assertEquals(
            listOf("https://example.com/a?b=1" to "https://example.com/a?b=1", "www.Example.org/x" to "https://www.Example.org/x"),
            linked("Spec: https://example.com/a?b=1 and\nwww.Example.org/x"),
        )
        assertEquals(listOf("HTTP://example.com" to "HTTP://example.com"), linked("HTTP://example.com"))
    }

    @Test
    fun `punctuation after an address is not part of it`() {
        assertEquals(listOf("https://example.com/a" to "https://example.com/a"), linked("See https://example.com/a."))
        assertEquals(listOf("https://example.com" to "https://example.com"), linked("(https://example.com), then"))
        assertEquals(
            listOf("https://en.wikipedia.org/wiki/Foo_(bar)" to "https://en.wikipedia.org/wiki/Foo_(bar)"),
            linked("(https://en.wikipedia.org/wiki/Foo_(bar))!"),
        )
        assertEquals(listOf("https://example.com/q" to "https://example.com/q"), linked("\"https://example.com/q\""))
    }

    @Test
    fun `other words are not links`() {
        assertEquals(emptyList(), linked("notes.md, v1.2, e.g. this"))
        assertEquals(emptyList(), linked("awww.example.com"))
        assertEquals(emptyList(), linked("https:// and http://."))
        assertEquals(emptyList(), linked("ftp://example.com"))
    }

    @Test
    fun `a title is the first line, cut when long`() {
        assertEquals("First line", Attachments.titleOf("\n  First line  \nsecond"))
        assertEquals("", Attachments.titleOf("   "))
        val long = Attachments.titleOf("x".repeat(100))
        assertEquals(Attachments.MAX_TITLE, long.length)
        assertEquals(Char(0x2026), long.last())
    }
}
