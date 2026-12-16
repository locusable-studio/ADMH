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
        private val heading = Regex("""^#{1,3}\s+""")
        private val titleLabel = Regex("""^(?:标题|Title)\s*[:：]\s*""", RegexOption.IGNORE_CASE)
        private val abstractLabel = Regex("""^(?:摘要|Summary)\s*[:：]\s*""", RegexOption.IGNORE_CASE)
        private val bodyLabel = Regex("""^(?:正文|Body)\s*[:：]\s*""", RegexOption.IGNORE_CASE)

        private val styledBodyLabel = Regex("""^\*\*(?:正文|Body)(?:[:：]\*\*|\*\*[:：]?)""", RegexOption.IGNORE_CASE)

        fun fromFields(title: String, abstract: String, body: String) = DailySummary(
            title.trim().replaceFirst(heading, "").replace("**", "").replaceFirst(titleLabel, "").trim().lines().first(),
            abstract.trim().removePrefix(">").trim().replace("**", "").replaceFirst(abstractLabel, "").trim(),
            body.trim().replaceFirst(styledBodyLabel, "").replaceFirst(bodyLabel, "").trim(),
        )

        fun parse(text: String): DailySummary {
            val lines = text.trim().lines()
            var index = 0
            fun line() = lines.getOrNull(index)?.trim().orEmpty()
            fun skipBlank() { while (index < lines.size && line().isBlank()) index++ }
            val first = line().replaceFirst(heading, "").replace("**", "")
            val title = if (titleLabel.containsMatchIn(first) || line().startsWith("# ")) {
                index++
                first.replaceFirst(titleLabel, "").ifBlank { skipBlank(); line().also { index++ } }
            } else ""
            skipBlank()
            val lead = line().removePrefix(">").trim().replace("**", "")
            val quote = if (abstractLabel.containsMatchIn(lead)) {
                index++
                lead.replaceFirst(abstractLabel, "").ifBlank { skipBlank(); line().also { index++ } }
            } else buildList {
                while (line().startsWith(">")) {
                    add(line().removePrefix(">").trim())
                    index++
                }
            }.joinToString("\n")
            skipBlank()
            return fromFields(title, quote, lines.drop(index).joinToString("\n"))
        }
    }
}
