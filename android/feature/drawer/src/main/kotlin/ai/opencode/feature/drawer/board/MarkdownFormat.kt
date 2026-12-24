package ai.opencode.feature.drawer.board

import ai.opencode.core.strings.localized
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.R
import androidx.compose.ui.text.TextRange

/** Markdown for the editor to put at its cursor; a new [id] is a new one. */
data class MarkdownInsertion(val id: Int, val markdown: String) {
    companion object {
        fun after(previous: MarkdownInsertion?, markdown: String) = MarkdownInsertion((previous?.id ?: 0) + 1, markdown)
    }
}

/**
 * What the Markdown editor's formatting buttons do to the text and its selection: wrap the words,
 * or start their lines.
 */
@Suppress("EnumEntryName")
enum class MarkdownFormat {
    heading, bold, italic, code, link, quote, list, checklist;

    data class Edit(val text: String, val selection: TextRange)

    val title: String
        get() = when (this) {
            heading -> localized(R.string.drawer_board_editor_heading)
            bold -> localized(R.string.drawer_board_editor_bold)
            italic -> localized(R.string.drawer_board_editor_italic)
            code -> localized(R.string.drawer_board_editor_code)
            link -> localized(R.string.drawer_board_editor_link)
            quote -> localized(R.string.drawer_board_editor_quote)
            list -> localized(R.string.drawer_board_editor_list)
            checklist -> localized(R.string.drawer_board_editor_checklist)
        }

    /** Null draws the letter itself: Bold's B and Italic's I. */
    val symbol: SFSymbol?
        get() = when (this) {
            heading -> SFSymbol.Number
            bold, italic -> null
            code -> SFSymbol.ChevronLeftForwardslashChevronRight
            link -> SFSymbol.Link
            quote -> SFSymbol.TextQuote
            list -> SFSymbol.ListBullet
            checklist -> SFSymbol.Checklist
        }

    private val linePrefix: String
        get() = when (this) {
            heading -> "## "
            quote -> "> "
            list -> "- "
            checklist -> "- [ ] "
            bold, italic, code, link -> ""
        }

    /** [text] with the format applied to [selection]. An empty selection leaves the cursor where the words go. */
    fun apply(text: String, selection: TextRange): Edit {
        val lower = selection.min.coerceIn(0, text.length)
        val upper = selection.max.coerceIn(lower, text.length)
        val picked = text.substring(lower, upper)

        fun wrap(open: String, close: String) = Edit(
            text.substring(0, lower) + open + picked + close + text.substring(upper),
            TextRange(lower + open.length, upper + open.length),
        )
        return when (this) {
            bold -> wrap("**", "**")
            italic -> wrap("_", "_")
            code -> if ('\n' in picked) wrap("```\n", "\n```") else wrap("`", "`")
            link -> {
                // With words picked, the address is what's left to write.
                val address = if (picked.isEmpty()) lower + 1 else upper + 3
                Edit("${text.substring(0, lower)}[$picked]()${text.substring(upper)}", TextRange(address))
            }
            heading, quote, list, checklist -> {
                val start = text.lastIndexOf('\n', lower - 1).takeIf { lower > 0 }?.plus(1) ?: 0
                val end = text.indexOf('\n', upper).takeIf { it >= 0 } ?: text.length
                val lines = text.substring(start, end).split("\n")
                Edit(
                    text.substring(0, start) + lines.joinToString("\n") { linePrefix + it } + text.substring(end),
                    TextRange(lower + linePrefix.length, upper + linePrefix.length * lines.size),
                )
            }
        }
    }

    companion object {
        /** [text] with [insertion] on a line of its own where the cursor is. */
        fun insert(insertion: String, text: String, offset: Int): Edit {
            val at = offset.coerceIn(0, text.length)
            val lead = if (at > 0 && text[at - 1] != '\n') "\n" else ""
            val trail = if (at < text.length && text[at] != '\n') "\n" else ""
            return Edit(text.substring(0, at) + lead + insertion + trail + text.substring(at), TextRange(at + lead.length + insertion.length))
        }
    }
}
