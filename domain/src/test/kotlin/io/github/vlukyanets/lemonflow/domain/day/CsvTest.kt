package io.github.vlukyanets.lemonflow.domain.day

import kotlin.test.Test
import kotlin.test.assertEquals

class CsvTest {

    @Test
    fun `plain fields are joined by commas and lines end with CRLF`() {
        assertEquals("a,b\r\n1,2\r\n", Csv.write(listOf(listOf("a", "b"), listOf("1", "2"))))
    }

    @Test
    fun `a field with a comma, a quote or a line break is quoted`() {
        assertEquals("\"Call, then mail\"", Csv.field("Call, then mail"))
        assertEquals("\"Read \"\"War and Peace\"\"\"", Csv.field("Read \"War and Peace\""))
        assertEquals("\"two\nlines\"", Csv.field("two\nlines"))
    }

    @Test
    fun `a text that would run as a formula shows as typed`() {
        assertEquals("'=HYPERLINK(1)", Csv.field("=HYPERLINK(1)"))
        assertEquals("'+1", Csv.field("+1"))
        assertEquals("'-report", Csv.field("-report"))
        assertEquals("'@here", Csv.field("@here"))
        assertEquals("\"'=A1,B1\"", Csv.field("=A1,B1"))
    }

    @Test
    fun `empty fields and Cyrillic pass as they are`() {
        assertEquals(",Отчёт,\r\n", Csv.write(listOf(listOf("", "Отчёт", ""))))
    }
}
