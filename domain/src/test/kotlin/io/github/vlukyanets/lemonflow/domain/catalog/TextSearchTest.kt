package io.github.vlukyanets.lemonflow.domain.catalog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TextSearchTest {

    @Test
    fun `words are split on blanks, without repeats`() {
        assertEquals(listOf("call", "Bank"), TextSearch.words("  call   Bank CALL "))
        assertEquals(emptyList(), TextSearch.words("   "))
    }

    @Test
    fun `every word must be in one of the texts, in any order`() {
        val words = TextSearch.words("bank call")

        assertTrue(TextSearch.matches(words, "Call the bank"))
        assertTrue(TextSearch.matches(words, "Call", "notes: about the bank"))
        assertFalse(TextSearch.matches(words, "Call mum", null))
        assertFalse(TextSearch.matches(emptyList(), "anything"))
    }

    @Test
    fun `case and yo are ignored`() {
        assertTrue(TextSearch.matches(TextSearch.words("ЕЛК"), "Купить ёлку"))
        assertTrue(TextSearch.matches(TextSearch.words("ёлка"), "елка на новый год"))
    }

    @Test
    fun `highlight marks every hit on one line`() {
        val snippet = TextSearch.highlight("Plan\nthe plan", TextSearch.words("plan"))

        assertEquals("Plan the plan", snippet.text)
        assertEquals(listOf(0..3, 9..12), snippet.hits)
    }

    @Test
    fun `overlapping hits merge`() {
        assertEquals(listOf(0..3), TextSearch.highlight("Anna", TextSearch.words("ann anna")).hits)
    }

    @Test
    fun `a short text is its own snippet`() {
        assertEquals(Snippet("buy milk", listOf(4..7)), TextSearch.snippet("buy milk", TextSearch.words("milk")))
    }

    @Test
    fun `a long text is cut around its first hit`() {
        val text = "a".repeat(100) + " needle " + "b".repeat(100)

        val snippet = TextSearch.snippet(text, TextSearch.words("needle"), length = 30)!!

        assertTrue(snippet.text.startsWith("…"))
        assertTrue(snippet.text.endsWith("…"))
        val hit = snippet.hits.single()
        assertEquals("needle", snippet.text.substring(hit.first, hit.last + 1))
    }

    @Test
    fun `no hit gives no snippet`() {
        assertNull(TextSearch.snippet("nothing here", TextSearch.words("milk")))
    }
}
