package com.locusable.admh.domain.memory

import org.json.JSONObject
import com.locusable.admh.agent.skill.SkillSchema

internal object DailySummaryValidation {
    val schema get() = SkillSchema.obj("title" to SkillSchema.string(),"body" to SkillSchema.string(),
        "highlights" to SkillSchema.array(SkillSchema.obj("text" to SkillSchema.string(),"sources" to SkillSchema.array(SkillSchema.string()))))

    fun validate(batch: DailyMemoryBatch, result: JSONObject) {
        SkillSchema.validate("daily_memory",schema,result,"result")
        require(result.getString("title").isNotBlank() && result.getString("title").length<=120)
        require(result.getString("body").isNotBlank() && result.getString("body").length<=12_000)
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
            val sources=h.getJSONArray("sources")
            require(sources.length() in 1..120)
            require((0 until sources.length()).all { sources.getString(it) in allowed })
        }
    }

}
