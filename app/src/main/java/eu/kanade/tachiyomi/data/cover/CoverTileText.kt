package eu.kanade.tachiyomi.data.cover

/** Turns a title into the lines shown on a neutral tile. Never returns initials. */
object CoverTileText {
    const val MAX_LINES = 4
    const val DEFAULT_LINE_CHARS = 16

    fun lines(title: String?, maxChars: Int = DEFAULT_LINE_CHARS, maxLines: Int = MAX_LINES): List<String> {
        val text = title?.trim().orEmpty()
        if (text.isEmpty()) return listOf("No title")
        val words = text.split(Regex("\\s+"))
        val result = mutableListOf<String>()
        var current = StringBuilder()
        for (word in words) {
            if (result.size == maxLines - 1 && current.isNotEmpty()) {
                // Keep the rest of the title on the last line, cut only if it is too long.
                current.append(' ').append(word)
                continue
            }
            if (current.isEmpty()) {
                current.append(word)
            } else if (current.length + 1 + word.length <= maxChars) {
                current.append(' ').append(word)
            } else {
                result.add(current.toString())
                current = StringBuilder(word)
            }
        }
        if (current.isNotEmpty()) {
            if (result.size >= maxLines) {
                result[maxLines - 1] = result[maxLines - 1] + " " + current
            } else {
                result.add(current.toString())
            }
        }
        val limited = result.take(maxLines)
        return limited.mapIndexed { index, line ->
            if (index == maxLines - 1 && line.length > maxChars + 8) line.take(maxChars + 8).trimEnd() + "…" else line
        }
    }

    /** True when the text is not an initials-style tile. */
    fun isFullTitleTile(title: String?, lines: List<String>): Boolean {
        val cleaned = title?.trim().orEmpty()
        if (cleaned.length <= 1) return true
        if (lines.isEmpty()) return false
        if (lines.size == 1 && lines[0].length <= 1) return false
        return lines.joinToString(" ").trim().isNotEmpty()
    }
}
