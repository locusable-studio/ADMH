package com.locusable.cuip.domain.card

import org.json.JSONObject

internal object NoteText {
    fun validate(value: String, evidence: String) {
        require(value.isNotBlank() && Charsets.UTF_8.newEncoder().canEncode(value)) { "正文含无效字符，请重新生成完整中文文本" }
        require(!value.contains('\uFFFD') || evidence.contains('\uFFFD')) { "正文出现损坏字符，请根据原文修复" }
    }

    fun edit(original: String, patch: JSONObject, source: String? = null): String {
        require(!patch.has("text")) { "局部替换与全文重写不能同时提交" }
        val edits = patch.getJSONArray("textEdits")
        require(edits.length() in 1..20)
        var result = original
        for (index in 0 until edits.length()) {
            val edit = edits.getJSONObject(index)
            val before = edit.getString("before")
            val after = edit.getString("after")
            require(before.isNotEmpty())
            val start = result.indexOf(before)
            require(start >= 0 && result.indexOf(before, start + 1) < 0) { "替换片段不存在或不唯一，不能猜测修改位置" }
            require(source == null || after.isEmpty() || source.contains(after)) { "新片段必须来自本次用户原文" }
            result = result.replaceRange(start, start + before.length, after)
        }
        validate(result, original + source.orEmpty())
        return result
    }
}
