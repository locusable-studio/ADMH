package com.locusable.admh.domain.memory

import com.locusable.admh.tools.JsonSchema
import org.json.JSONObject

internal object DailySummaryValidation {
    val schema get() = JsonSchema.obj("title" to JsonSchema.string(),"body" to JsonSchema.string(),
        "highlights" to JsonSchema.array(JsonSchema.obj("text" to JsonSchema.string(),"sources" to JsonSchema.array(JsonSchema.string()))))

    private val clockTime = Regex("(?<![0-9])(?:[01]?[0-9]|2[0-3])[:：][0-5][0-9](?:[:：][0-5][0-9])?(?![0-9])")

    private fun validateTime(text: String) {
        require(!clockTime.containsMatchIn(text)) { "全天总结不能包含具体时刻，请使用凌晨、上午、中午、下午、晚上等宽泛时段" }
    }

    fun validate(batch: DailyMemoryBatch, result: JSONObject) {
        JsonSchema.validate("daily_memory",schema,result,"result")
        require(result.getString("title").isNotBlank() && result.getString("title").length<=120)
        require(result.getString("body").isNotBlank() && result.getString("body").length<=12_000)
        require(!Regex("(?m)^\\s{0,3}#{1,6}(?:\\s|$)|^\\s*(?:=+|-{2,})\\s*$").containsMatchIn(result.getString("body"))) {
            "全天总结必须使用自然段叙述，不能使用 Markdown 标题或分割线"
        }
        validateTime(result.getString("title"))
        validateTime(result.getString("body"))
        val allowed=batch.rows.map { it.id }.toMutableSet()
        batch.previous?.optJSONArray("highlights")?.let { list ->
            for(i in 0 until list.length()) {
                val ids=list.getJSONObject(i).getJSONArray("sources")
                for(j in 0 until ids.length()) allowed+=ids.getString(j)
            }
        }
        val highlights=result.getJSONArray("highlights")
        require(highlights.length()<=10)
        for(i in 0 until highlights.length()) {
            val h=highlights.getJSONObject(i)
            require(h.getString("text").isNotBlank() && h.getString("text").length<=500)
            validateTime(h.getString("text"))
            val sources=h.getJSONArray("sources")
            require(sources.length() in 1..120)
            require((0 until sources.length()).all { sources.getString(it) in allowed })
        }
    }

}
