package com.locusable.admh.data.memory

internal data class JournalReplacement(val field: String, val before: String, val after: String, val all: Boolean = false)

internal data class JournalChange private constructor(
    val original: JournalBlock,
    val newTitle: String?,
    val newBody: String,
    val replacements: List<JournalReplacement>,
    val done: Boolean? = null,
) {
    constructor(original: JournalBlock, newTitle: String?) : this(original, newTitle, original.body, emptyList())

    companion object {
        fun update(original: JournalBlock, title: String, body: String, done: Boolean?): JournalChange {
            require(title.isNotBlank() && title.length <= 4000 && (body == original.body || body.length <= 4000))
            require(done == null || original.kind == "todo")
            require(title != original.title || body != original.body || done != null && done != original.done) { "记录没有变化" }
            return JournalChange(original, title, body, emptyList(), done)
        }

        fun replace(original: JournalBlock, edits: List<JournalReplacement>, done: Boolean? = null): JournalChange {
            require(done == null || original.kind == "todo")
            require(edits.isNotEmpty() && edits.all { it.field == "title" || it.field == "body" })
            val title = replaceText(original.title, edits.filter { it.field == "title" })
            val body = replaceText(original.body, edits.filter { it.field == "body" })
            require(title.isNotBlank()) { "修改后标题不能为空" }
            require(title != original.title || body != original.body) { "修改前后没有变化" }
            return JournalChange(original, title, body, edits, done)
        }

        // Locate every match in the original, so edits cannot change what later edits match.
        private fun replaceText(text: String, edits: List<JournalReplacement>): String {
            if (edits.isEmpty()) return text
            val matches = mutableListOf<Pair<Int, JournalReplacement>>()
            for (edit in edits) {
                require(edit.before.isNotBlank() && edit.before != edit.after) { "请提供具体且不同的修改前后片段" }
                var at = text.indexOf(edit.before)
                require(at >= 0) { "当前字段没有该片段，请用 read_journal 核对原文" }
                require(edit.all || at == text.lastIndexOf(edit.before)) {
                    "片段出现多次，请带上相邻文字定位。用户明确要求全部替换时才填 all=true"
                }
                while (at >= 0) {
                    matches.add(at to edit)
                    at = text.indexOf(edit.before, at + edit.before.length)
                }
            }
            val length = matches.fold(text.length.toLong()) { n, (_, edit) -> n - edit.before.length + edit.after.length }
            require(length in 0L..4000L) { "修改后的字段不能超过 4000 字" }
            return buildString {
                var cursor = 0
                for ((at, edit) in matches.sortedBy { it.first }) {
                    require(at >= cursor) { "替换片段重叠，请合并为一处修改" }
                    append(text, cursor, at)
                    append(edit.after)
                    cursor = at + edit.before.length
                }
                append(text, cursor, text.length)
            }
        }
    }
}
