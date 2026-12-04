package com.locusable.admh.skill

import org.json.JSONArray
import org.json.JSONObject

internal data class SkillDefinition(val name: String, val description: String, val content: String)

internal class SkillRegistry(skills: List<SkillDefinition>) {
    private val definitions = skills.associateBy { it.name }
    init {
        require(definitions.size == skills.size) { "Duplicate skill name" }
        require(skills.all { it.name.isNotBlank() && it.description.isNotBlank() && it.content.isNotBlank() })
    }

    fun catalog(excluding: Set<String> = emptySet()): String {
        val available = definitions.values.filterNot { it.name in excluding }.sortedBy { it.name }
        if (available.isEmpty()) return ""
        return available.joinToString("\n",
            prefix = "【可用技能】\n执行相关任务前调用 skill 加载全文，不根据简介猜测规则：\n") {
            "${it.name}: ${it.description.take(500)}"
        }
    }

    fun load(name: String): JSONObject {
        val skill = requireNotNull(definitions[name]) { "Unknown skill: $name" }
        return JSONObject().put("name", skill.name).put("content", skill.content)
    }

    fun instructions(names: Collection<String> = definitions.keys): String =
        definitions.values.filter { it.name in names }.joinToString("\n\n") { "【${it.name}】\n${it.content}" }

    fun publish(history: JSONArray) {
        val catalog = catalog()
        if ((0 until history.length()).any { history.getJSONObject(it).optString("skill_catalog") == catalog }) return
        history.put(JSONObject().put("role", "user").put("content", catalog).put("skill_catalog", catalog))
    }
}
