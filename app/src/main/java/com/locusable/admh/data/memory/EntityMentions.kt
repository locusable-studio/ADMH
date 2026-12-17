package com.locusable.admh.data.memory

import java.util.Locale

private val hanGap = Regex("""(?<=[\u3400-\u9fff])\p{Zs}+(?=[\u3400-\u9fff])""")
private val genericNames = setOf("我","你","他","她","我们","你们","他们","本人","有人","对方","大家","同事","同学","客户","朋友","领导","某人","未知","说话人","发言人","unknown","someone")

internal fun entityName(value: String): String? {
    val name = value.trim().replace(hanGap,"")
    return name.takeIf {
        it.length in 1..80 && it.none { c -> c == '[' || c == ']' || c.isISOControl() } &&
            it.any(Char::isLetterOrDigit) && it.lowercase(Locale.ROOT) !in genericNames
    }
}

internal fun entityText(text: String) = text.replace(hanGap,"")

internal fun mentionsEntity(source: String, name: String) = entityPosition(source,name) >= 0

internal fun entityPosition(source: String, name: String, start: Int = 0): Int {
    if (name.isBlank()) return -1
    fun word(c: Char?) = c != null && (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_')
    var at = source.indexOf(name,start,ignoreCase=true)
    while (at >= 0) {
        if (!(word(name.first()) && word(source.getOrNull(at-1))) &&
            !(word(name.last()) && word(source.getOrNull(at+name.length)))) return at
        at = source.indexOf(name,at+1,ignoreCase=true)
    }
    return -1
}

internal fun mentionExcerpt(text: String, names: Collection<String>): String? {
    val source = entityText(text)
    for (name in names) {
        val index = entityPosition(source,name)
        if (index >= 0) return source.substring(maxOf(0,index-50),minOf(source.length,index+name.length+80))
    }
    return null
}

internal fun groundedEntities(names: Collection<String>, evidence: Iterable<String>): Set<String> {
    if (names.isEmpty()) return emptySet()
    val sources = evidence.map(::entityText)
    return names.mapNotNull(::entityName).distinctBy { it.lowercase(Locale.ROOT) }
        .filterTo(linkedSetOf()) { name -> sources.any { mentionsEntity(it,name) } }
}
