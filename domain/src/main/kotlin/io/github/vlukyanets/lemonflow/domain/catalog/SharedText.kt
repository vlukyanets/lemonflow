package io.github.vlukyanets.lemonflow.domain.catalog

import io.github.vlukyanets.lemonflow.domain.attach.Attachments
import java.net.URI

/**
 * CAT-12: what a text shared from another app becomes: the new item's [title] and, when the
 * shared text says more than the title, an [attachment] holding it (a link or a text, ATT-1) with
 * its own [attachmentTitle] (blank: the attachment names itself).
 */
data class SharedDraft(val title: String, val attachment: String?, val attachmentTitle: String)

object SharedText {

    /**
     * Reads a share's text and subject (Android's EXTRA_TEXT and EXTRA_SUBJECT). The title is the
     * subject, else the link's site, else the text's first line; a link, or a text longer than its
     * title, is attached. Null when there is nothing to keep.
     */
    fun draft(text: String?, subject: String?): SharedDraft? {
        val body = text?.trim().orEmpty()
        val heading = subject?.let(Attachments::titleOf)?.takeIf { it.isNotEmpty() }
        if (body.isEmpty()) return heading?.let { SharedDraft(it, null, "") }

        val link = Attachments.linkOf(body)
        val title = heading ?: link?.let(::siteOf) ?: Attachments.titleOf(body)
        val attachment = when {
            link != null -> body
            body != title -> body
            else -> null
        }
        // A link takes the page's name when the share gave one; a text names itself.
        val attachmentTitle = if (link != null) heading.orEmpty() else ""
        return SharedDraft(title, attachment, attachmentTitle)
    }

    /** "https://www.example.com/page" -> "example.com". */
    private fun siteOf(link: String): String? =
        runCatching { URI(link).host }.getOrNull()?.removePrefix("www.")?.takeIf { it.isNotEmpty() }
}
