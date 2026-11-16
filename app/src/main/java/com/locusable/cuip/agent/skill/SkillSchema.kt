package com.locusable.cuip.agent.skill

import org.json.JSONArray
import org.json.JSONObject

internal object SkillSchema {
    fun string(vararg choices: String): JSONObject = JSONObject().put("type", "string").apply {
        if (choices.isNotEmpty()) put("enum", JSONArray(choices.toList()))
    }
    fun array(items: JSONObject) = JSONObject().put("type", "array").put("items", items)
    fun obj(vararg fields: Pair<String, JSONObject>, required: List<String> = fields.map { it.first }): JSONObject =
        JSONObject().put("type", "object").put("properties", JSONObject().apply { fields.forEach { put(it.first, it.second) } })
            .put("required", JSONArray(required)).put("additionalProperties", false)

    fun validate(skill: String, schema: JSONObject, value: Any?, path: String) {
        fun check(valid: Boolean, message: String) { if (!valid) throw SkillFailure(skill, path, message) }
        val alternatives = schema.optJSONArray("anyOf") ?: schema.optJSONArray("oneOf")
        if (alternatives != null) {
            val matches = (0 until alternatives.length()).count { index ->
                try { validate(skill, alternatives.getJSONObject(index), value, path); true }
                catch (_: SkillFailure) { false }
            }
            check(if (schema.has("oneOf")) matches == 1 else matches > 0, "字段不符合任何允许的结构")
            return
        }
        val types = schema.optJSONArray("type")
        if (types != null && (value == null || value === JSONObject.NULL)) {
            check((0 until types.length()).any { types.getString(it) == "null" }, "字段不能为null")
            return
        }
        val type = if (types == null) schema.getString("type") else types.getString(0)

        check(when (type) {
            "string" -> value is String
            "object" -> value is JSONObject
            "array" -> value is JSONArray
            "boolean" -> value is Boolean
            "integer" -> value is Number && value.toDouble().isFinite() && value.toDouble() == value.toLong().toDouble()
            else -> error("未支持的 skill schema 类型：$type")
        }, "字段类型必须为$type")
        schema.optJSONArray("enum")?.let { choices ->
            check((0 until choices.length()).any { choices.get(it) == value }, "字段值不在允许范围内")
        }
        when (value) {
            is JSONObject -> {
                val properties = schema.getJSONObject("properties")
                val required = schema.getJSONArray("required")
                for (index in 0 until required.length()) {
                    val key = required.getString(index)
                    if (!value.has(key)) throw SkillFailure(skill, "$path.$key", "缺少必填字段")
                }
                value.keys().forEach { key ->
                    if (!properties.has(key)) throw SkillFailure(skill, "$path.$key", "不支持此字段")
                    validate(skill, properties.getJSONObject(key), value.get(key), "$path.$key")
                }
            }
            is JSONArray -> for (index in 0 until value.length()) validate(skill, schema.getJSONObject("items"), value.get(index), "$path[$index]")
        }
    }
}
