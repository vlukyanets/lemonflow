package io.github.vlukyanets.lemonflow.domain.catalog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SharedTextTest {

    @Test
    fun `a shared page is titled by its subject and attached as a link named the same`() {
        assertEquals(
            SharedDraft("Kotlin 2.4 release notes", "https://kotlinlang.org/docs/whatsnew24.html", "Kotlin 2.4 release notes"),
            SharedText.draft("https://kotlinlang.org/docs/whatsnew24.html", "Kotlin 2.4 release notes"),
        )
    }

    @Test
    fun `a bare link with no subject is titled by its site`() {
        assertEquals(
            SharedDraft("youtube.com", "https://www.youtube.com/watch?v=abc", ""),
            SharedText.draft("  https://www.youtube.com/watch?v=abc\n", null),
        )
    }

    @Test
    fun `a short one-line text is only the title`() {
        assertEquals(SharedDraft("Call the bank", null, ""), SharedText.draft("Call the bank", null))
    }

    @Test
    fun `a longer text is titled by its first line and attached whole`() {
        val text = "Groceries\nmilk\nbread https://shop.example.com/list"

        assertEquals(SharedDraft("Groceries", text, ""), SharedText.draft(text, null))
    }

    @Test
    fun `a first line past the title limit is cut and the text attached`() {
        val text = "a".repeat(80)

        val draft = SharedText.draft(text, null)!!

        assertEquals(60, draft.title.length)
        assertEquals(text, draft.attachment)
    }

    @Test
    fun `a text with a subject keeps the subject as title and the text as attachment`() {
        assertEquals(SharedDraft("Meeting notes", "Call the bank", ""), SharedText.draft("Call the bank", "Meeting notes"))
    }

    @Test
    fun `a subject alone is the title`() {
        assertEquals(SharedDraft("Read later", null, ""), SharedText.draft("  ", "Read later"))
    }

    @Test
    fun `nothing shared gives nothing`() {
        assertNull(SharedText.draft(null, null))
        assertNull(SharedText.draft(" \n ", "  "))
    }
}
