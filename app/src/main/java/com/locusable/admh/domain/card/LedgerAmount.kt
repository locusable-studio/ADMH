package com.locusable.admh.domain.card

import java.math.BigDecimal

internal fun hasCompleteAmountEvidence(original: String, evidence: String): Boolean {
    if (evidence.isBlank()) return false
    val amountCharacters = "0123456789０１２３４５６７８９零〇一二两三四五六七八九十百千万亿点元块角毛分"
    var start = original.indexOf(evidence)
    while (start >= 0) {
        val prefix = original.substring(0, start).trimEnd()
        val suffix = original.substring(start + evidence.length).trimStart()
        val before = prefix.lastOrNull().let { char ->
            if (char in listOf('.', ',', '，', '．') && evidence.first().isDigit())
                prefix.dropLast(1).lastOrNull()?.takeIf { it.isDigit() }
            else char
        }
        val after = suffix.firstOrNull().let { char ->
            if (char in listOf('.', ',', '，', '．') && evidence.last().isDigit())
                suffix.drop(1).firstOrNull()?.takeIf { it.isDigit() }
            else if (char in listOf('.', ',', '，', '．')) null else char
        }
        if ((before == null || before !in amountCharacters) &&
            (after == null || after !in amountCharacters)) return true
        start = original.indexOf(evidence, start + 1)
    }
    return false
}

internal fun ledgerAmountFromText(source: String): BigDecimal? = runCatching {
    val text = source.trim().replace(",", "").replace("，", "")
        .replace(Regex("^(人民币|美元|欧元|港币|日元|CNY|USD|EUR|HKD|JPY|[¥￥$€])\\s*"), "")
        .replace(Regex("\\s*(人民币|美元|欧元|港币|日元|CNY|USD|EUR|HKD|JPY)$"), "")
        .replace("块钱", "元").replace("块", "元").replace("毛", "角").removeSuffix("钱")
    fun number(value: String): BigDecimal {
        value.toBigDecimalOrNull()?.let { return it }
        val scaled = Regex("([0-9]+(?:\\.[0-9]+)?)([百千万亿])").matchEntire(value)
        if (scaled != null) return scaled.groupValues[1].toBigDecimal() * BigDecimal(
            when (scaled.groupValues[2]) { "百" -> 100; "千" -> 1000; "万" -> 10000; else -> 100000000 })
        val digits = mapOf('零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)
        val parts = value.split('点')
        require(parts.size <= 2 && parts[0].isNotEmpty())
        require(!Regex("[百千万亿][一二两三四五六七八九]$").containsMatchIn(parts[0]))
        require(!Regex("[一二两三四五六七八九][零〇一二两三四五六七八九]").containsMatchIn(parts[0]))
        var total = 0L
        var section = 0L
        var digit = 0L
        parts[0].forEach { char ->
            if (char in digits) digit = digits.getValue(char).toLong()
            else {
                val unit = when (char) { '十' -> 10; '百' -> 100; '千' -> 1000; '万' -> 10000; '亿' -> 100000000; else -> error("金额格式不明确") }
                if (unit < 10000) { section += (if (digit == 0L) 1L else digit) * unit; digit = 0 }
                else { total = if (unit == 10000) total + (section + digit) * unit else (total + section + digit) * unit; section = 0; digit = 0 }
            }
        }
        val integer = BigDecimal(total + section + digit)
        return if (parts.size == 1) integer else {
            require(parts[1].isNotEmpty())
            integer + ("0." + parts[1].map { digits.getValue(it) }.joinToString("")).toBigDecimal()
        }
    }
    val money = Regex("(?:(.+?)元)?(?:(.+?)角)?(?:(.+?)分)?").matchEntire(text)
    if (money != null && money.groupValues.drop(1).any { it.isNotEmpty() }) {
        money.groupValues.drop(1).mapIndexed { index, part ->
            if (part.isEmpty()) BigDecimal.ZERO else number(part).movePointLeft(index)
        }.fold(BigDecimal.ZERO, BigDecimal::add)
    } else number(text)
}.getOrNull()
