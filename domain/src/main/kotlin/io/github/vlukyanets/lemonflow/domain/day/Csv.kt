package io.github.vlukyanets.lemonflow.domain.day

/**
 * DAY-10: history as CSV (RFC 4180): fields joined by commas, lines ended by CRLF; a field with a
 * comma, a quote or a line break is quoted, its quotes doubled.
 */
object Csv {
    /** Characters a spreadsheet takes as the start of a formula. */
    private val FORMULA_STARTS = setOf('=', '+', '-', '@', '\t', '\r')

    fun write(rows: List<List<String>>): String = buildString {
        for (row in rows) {
            row.joinTo(this, ",") { field(it) }
            append("\r\n")
        }
    }

    /**
     * One field. A text a spreadsheet would run as a formula (a title shared from another app
     * may be "=HYPERLINK(...)") gets a leading apostrophe, so it shows as typed.
     */
    fun field(value: String): String {
        val safe = if (value.firstOrNull() in FORMULA_STARTS) "'$value" else value
        val quoted = safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (quoted) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }
}
