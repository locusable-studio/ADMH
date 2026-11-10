package com.locusable.cuip.domain.card

import org.json.JSONObject

data class MeasurementEntry(val metric: String, val value: String, val unit: String) {
    init {
        require(metric.isNotBlank() && metric.length <= 60)
        require(value.length <= 32 && numericValue.matches(value))
        require(unit.length <= 24 && !currencyAtStart.containsMatchIn(unit))
    }

    val quantity: String get() = listOf(value, unit).filter { it.isNotEmpty() }.joinToString(" ")

    fun toJson(): JSONObject = JSONObject().put("metric", metric).put("value", value).put("unit", unit)

    internal fun hasEvidence(original: String): Boolean {
        val suffix = if (unit.isEmpty()) "(?![$numberCharacters]|[,.，．][0-9０-９])"
            else """\s*""" + Regex.escape(unit)
        val number = Regex("""(?<![$numberCharacters+−\-负負])(?<![0-9０-９][,.，．])""" +
            Regex.escape(value) + suffix)
        return number.findAll(original).any { match ->
            val before = original.substring(0, match.range.first).trimEnd()
            val after = original.substring(match.range.last + 1).trimStart()
            !currencyAtEnd.containsMatchIn(before) && !before.endsWith("零下") &&
                (unit.isNotEmpty() || !currencyAtStart.containsMatchIn(after))
        }
    }

    companion object {
        private const val numberCharacters = "0-9０-９零〇一二两兩三四五六七八九十百千万萬亿億点點"
        private val numericValue = Regex("(?:[+−\\-负負]|零下)?(?:[0-9０-９]+(?:[.．][0-9０-９]+)?[百千万萬亿億]?|[零〇一二两兩三四五六七八九十百千万萬亿億]+(?:[点點][零〇一二两兩三四五六七八九]+)?)")
        private const val currency = """(?:\p{Sc}|人民币|人民幣|美元|欧元|歐元|港币|港幣|日元|英镑|英鎊|元|块钱|塊錢|块(?![砖磚板])|塊(?![砖磚板])|CNY\b|RMB\b|USD\b|EUR\b|HKD\b|JPY\b|GBP\b)"""
        private val currencyAtStart = Regex("^$currency", RegexOption.IGNORE_CASE)
        private val currencyAtEnd = Regex("$currency$", RegexOption.IGNORE_CASE)

        internal fun fromJson(json: JSONObject): MeasurementEntry {
            fun field(key: String): String = (json.get(key) as? String)?.trim()
                ?: throw IllegalArgumentException("数值字段格式不正确")
            return MeasurementEntry(field("metric"), field("value"), field("unit"))
        }

        internal fun read(record: JSONObject?): MeasurementEntry? =
            record?.optJSONObject("measurementEntry")?.let { runCatching { fromJson(it) }.getOrNull() }
    }
}
