package com.locusable.admh.data.memory

import com.locusable.admh.data.ContentIndex
import java.util.Locale

/** An empty name means the mention remains in the text without an identity. */
internal data class EntityDecision(
    val mention: String, val name: String, val pageId: String, val sources: Set<String>, val addAlias: Boolean,
)

internal fun entityKey(value: String) = entityText(value.trim()).lowercase(Locale.ROOT)
internal val JournalPage.names get() = listOf(name) + aliases

private fun spelling(name: String) = entityKey(name).filterNot { it == '·' || it == '•' || it.isWhitespace() }

internal fun closeSpelling(left: String, right: String): Boolean {
    val a = spelling(left)
    val b = spelling(right)
    if (a == b) return true
    if (minOf(a.length,b.length) < 3 || kotlin.math.abs(a.length-b.length) > 1) return false
    if (a.filter(Char::isDigit) != b.filter(Char::isDigit)) return false
    val i = a.commonPrefixWith(b).length
    return a.drop(i + if (a.length >= b.length) 1 else 0) == b.drop(i + if (b.length >= a.length) 1 else 0)
}

internal class EntityCatalog(val pages: List<JournalPage>, private val sound: (String) -> String = { it }) {
    val byId = pages.associateBy { it.id }
    private val byName = pages.flatMap { p -> p.names.map { entityKey(it) to p } }.groupBy({ it.first },{ it.second })
    fun owners(name: String) = byName[entityKey(name)].orEmpty().distinctBy { it.id }
    fun exact(name: String) = owners(name).singleOrNull()
    private val pronunciations = mutableMapOf<String,String>()
    private fun pronunciation(name: String) = pronunciations.getOrPut(name) { sound(spelling(name)) }
    fun similar(a: String, b: String) = closeSpelling(a,b) ||
        (a.length == b.length && a.length >= 2 && pronunciation(a) == pronunciation(b))

    fun select(text: String, required: Set<String> = emptySet(), semantic: List<String> = emptyList(),
        limit: Int = Int.MAX_VALUE): List<JournalPage> {
        val normalized = entityText(text)
        val terms = ContentIndex.terms(normalized)
        val (direct,others) = pages.partition { page ->
            page.id in required || page.names.any { mentionsEntity(normalized,entityText(it)) }
        }
        if (direct.size >= limit) return direct.take(limit).sortedBy { it.id }
        val ranked = others.map { page ->
            page to ContentIndex.terms((page.names + page.description).joinToString(" ")).sumOf { if (it in terms) it.length else 0 }
        }.filter { it.second > 0 }.sortedByDescending { it.second }
        val directIds = direct.mapTo(hashSetOf()) { it.id }
        val related = JournalVectors.fuse(ranked.map { it.first.id },semantic.filterNot(directIds::contains))
            .mapNotNull(byId::get).take((minOf(50,limit) - direct.size).coerceAtLeast(0))
        return (direct + related).sortedBy { it.id }
    }

    /** Similarity is only a reason to inspect a candidate. It never proves identity. */
    fun candidates(query: String): List<JournalPage> {
        val key = entityKey(query)
        val text = spelling(key)
        if (text.isEmpty()) return emptyList()
        val grams = text.windowed(2).toSet()
        return pages.mapNotNull { page ->
            val score = page.names.maxOf { name ->
                val candidate = spelling(name)
                when {
                    key == entityKey(name) -> 1000
                    similar(text,candidate) -> 800
                    minOf(text.length,candidate.length) >= 2 &&
                        (candidate.contains(text) || text.contains(candidate)) -> 600
                    else -> candidate.windowed(2).count { it in grams } * 10
                }
            }
            val rank = if (score == 0 && key.length >= 2 && mentionsEntity(page.description,key)) 1 else score
            if (rank > 0) page to rank else null
        }.sortedWith(compareByDescending<Pair<JournalPage,Int>> { it.second }.thenBy { it.first.id })
            .take(5).map { it.first }
    }

    fun ambiguous(name: String, visible: Set<String> = emptySet()) = owners(name).isEmpty() && pages.any { page ->
        page.id !in visible && page.names.any { alternative ->
            similar(name,alternative) || (name.length >= 2 && alternative.length > name.length &&
                mentionsEntity(alternative,name))
        }
    }

    // A short alias inside a longer name (e.g. a character inside a film title) is not a separate mention.
    fun grounded(name: String, text: String, extra: Collection<String> = emptyList()): Boolean {
        val value = entityKey(name)
        val source = entityKey(text)
        var at = entityPosition(source,value)
        if (at < 0) return false
        val longer = (byName.keys.asSequence() + extra.asSequence().map(::entityKey))
            .filter { it.length > value.length && it.contains(value) }.toList()
        while (at >= 0) {
            val covered = longer.any { full ->
                entityPosition(source,full,maxOf(0,at + value.length - full.length)) in 0..at
            }
            if (!covered) return true
            at = entityPosition(source,value,at+1)
        }
        return false
    }
}
