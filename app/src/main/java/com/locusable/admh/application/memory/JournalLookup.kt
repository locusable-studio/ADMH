package com.locusable.admh.application.memory

import com.locusable.admh.tools.ToolCall
import org.json.JSONObject

/** A failed filter must not silently reuse an earlier day or the default all-history range. */
internal class JournalLookup {
    var invalidRange = false
        private set
    private var attempted = false
    private var succeeded = false

    fun incompleteRead() {
        attempted = true
    }

    fun invalidateRange() {
        invalidRange = true
        succeeded = false
    }

    fun available(catalog: JournalToolCatalog): List<String> = if (invalidRange)
        listOf("resolve_datetime","resolve_search_date_range") else catalog.available()

    fun observe(call: ToolCall, output: JSONObject) {
        val failed = output.has("error") || output.has("field") && output.has("action")
        if (call.name == "resolve_search_date_range") {
            if (failed) {
                output.put("instruction","日期范围未生效，先修正日期。不能沿用先前范围或擅自改查全部历史。")
            } else {
                attempted = invalidRange
                succeeded = false
            }
            invalidRange = failed
        } else if (JournalToolRegistry.isLookup(call.name)) {
            attempted = true
            if (!failed) succeeded = true
        }
    }

    fun validate(answering: Boolean) {
        require(!invalidRange) { "日期范围未生效，请先修正。无法确定日期时说明原因并标记 task_failed。" }
        require(!answering || !attempted || succeeded) { "本次查询均未成功，不能据此判断没有记录。请修正后重查，确实无法查询时标记 task_failed。" }
    }
}
