package com.locusable.admh.domain.memory

internal data class DailySummary(val title: String, val abstract: String, val body: String) {
    fun markdown(preview: Boolean = false): String = listOfNotNull(
        title.takeIf(String::isNotBlank)?.let { "# $it" },
        abstract.takeIf(String::isNotBlank)?.prependIndent("> "),
        when {
            !preview -> body
            title.isNotBlank() || abstract.isNotBlank() -> null
            body.length <= 120 -> body
            else -> body.take(120).trimEnd() + "…"
        },
    ).filter(String::isNotBlank).joinToString("\n\n")

    companion object {
        private val heading = Regex("""^#{1,6}[ \t]+""")
        private fun label(names: String) = Regex(
            """^(?:(?:$names)[ \t]*[:：]|\*\*(?:$names)(?:[:：]\*\*|\*\*(?:[ \t]*[:：]|(?=[ \t]|$))))[ \t]*""",
            RegexOption.IGNORE_CASE,
        )
        private val titleLabel = label("标题|Title")
        private val abstractLabel = label("摘要|Summary")
        private val bodyLabel = label("正文|Body")
        private val boldBody = Regex("""^\*\*(?:正文|Body)\*\*""", RegexOption.IGNORE_CASE)

        private fun unquote(line: String) = line.removePrefix(">").removePrefix(" ")

        private fun stripLabel(line: String, label: Regex): String? {
            if (label.containsMatchIn(line)) return line.replaceFirst(label, "")
            val trimmed = line.trimEnd()
            if (!trimmed.startsWith("**") || !trimmed.endsWith("**") || trimmed.length < 4) return null
            val inner = trimmed.removeSurrounding("**")
            return if (label.containsMatchIn(inner)) inner.replaceFirst(label, "") else null
        }

        fun fromFields(title: String, abstract: String, body: String): DailySummary {
            val first = title.trim().lineSequence().first().replaceFirst(heading, "")
            val name = (stripLabel(first, titleLabel) ?: first).trim()
            val lead = abstract.trim().let { stripLabel(it, abstractLabel) ?: it }.trim()
            val opening = if (lead.startsWith(">")) lead.lines().joinToString("\n", transform = ::unquote) else lead
            return DailySummary(name, opening, cleanBody(body))
        }

        private fun cleanBody(body: String): String {
            val text = body.trim('\r', '\n')
            val first = text.substringBefore('\n')
            val content = stripLabel(first, bodyLabel) ?: return text.replaceFirst(boldBody, "")
            return (content + text.drop(first.length)).trim('\r', '\n')
        }

        fun parse(text: String): DailySummary {
            val lines = text.lines()
            var index = 0
            fun line() = lines.getOrNull(index)?.trimStart().orEmpty()
            fun skipBlank() { while (index < lines.size && line().isBlank()) index++ }
            fun field(value: String): String {
                index++
                if (value.isNotBlank()) return value.trim()
                skipBlank()
                return line().trim().also { index++ }
            }
            skipBlank()
            val first = line().replaceFirst(heading, "")
            val title = stripLabel(first, titleLabel)?.let(::field) ?: if (line().startsWith("# ")) field(first) else ""
            skipBlank()
            val lead = unquote(line())
            val opening = stripLabel(lead, abstractLabel)?.let(::field) ?: buildList {
                while (line().startsWith(">")) {
                    add(unquote(line()))
                    index++
                }
            }.joinToString("\n")
            skipBlank()
            return DailySummary(title, opening, cleanBody(lines.drop(index).joinToString("\n")))
        }
    }
}
