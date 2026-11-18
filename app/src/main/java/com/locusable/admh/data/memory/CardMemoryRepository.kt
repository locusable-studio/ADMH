package com.locusable.admh.data.memory

import android.content.Context
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.ContentIndex
import com.locusable.admh.data.index.ContentVectors
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.memory.CardMemory
import com.locusable.admh.symbols.SymbolMatcher
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object CardMemoryRepository {
    suspend fun search(context: Context, query: String, excludeId: String, after: Long = 0, before: Long = Long.MAX_VALUE): List<CardMemory> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext CardRepository.list(context)
            .filter { it.createdAt >= after && it.createdAt < before && it.id != excludeId && !it.archived && it.intakeComplete }.take(50)
            .map { memory(it) }
        val (lexical, vectorRecords) = CardRepository.indexedSearch(context, query, excludeId, after, before)
        val vector = if (vectorRecords.isEmpty()) null else try { SymbolMatcher.embedContent(context, query) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { null }
            catch (_: LinkageError) { null }
        val semantic = if (vector == null) emptyList() else vectorRecords.mapNotNull { record ->
            ContentVectors.read(java.io.File(com.locusable.admh.data.AppStorage.directory(context, "recordings/cards"), "${record.id}.vector"), record.fingerprint)?.let { record.id to cosine(vector, it) }
        }.filter { it.second > 0.0 }.sortedByDescending { it.second }
        val scores = mutableMapOf<String, Double>()
        for (ranking in listOf(lexical.map { it.id }, semantic.map { it.first })) {
            ranking.take(50).forEachIndexed { index, id -> scores[id] = (scores[id] ?: 0.0) + 1.0 / (60 + index + 1) }
        }
        val byId = (lexical + vectorRecords).associateBy { it.id }
        buildList {
            for ((id, _) in scores.entries.sortedByDescending { it.value }) {
                if (size >= 50) break
                val record = CardRepository.get(context, id) ?: continue
                if (record.archived || !record.intakeComplete || ContentVectors.fingerprint(record) != byId.getValue(id).fingerprint) continue
                add(memory(record))
            }
        }
    }

    suspend fun read(context: Context, id: String): CardMemory = withContext(Dispatchers.IO) {
        val record = requireNotNull(CardRepository.get(context, id)) { "卡片不存在，请重新检索" }
        require(!record.archived && record.intakeComplete) { "卡片已归档或未完成，请重新检索" }
        memory(record, full = true)
    }

    private fun memory(record: CardRecord, full: Boolean = false): CardMemory {
        val text = if (record.category == "note") record.text else ContentVectors.source(record)
        var end = if (full) text.length else minOf(1200, text.length)
        if (end > 0 && end < text.length && text[end - 1].isHighSurrogate()) end--
        return CardMemory(record.id, record.revision, text.substring(0, end), record.category, record.createdAt,
            record.items.filterNot { it.archived }.map { it.name }.take(20),
            record.ledgerEntry?.people.orEmpty(), record.ledgerEntry?.items.orEmpty(),
            record.measurementEntry, end < text.length, record.reminderAt, record.reminderState, record.reminderText, record.ledgerEntry, record.zoneId)
    }

    internal fun terms(query: String): Set<String> = ContentIndex.terms(query)

    internal fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.size != b.size || a.isEmpty()) return 0.0
        var dot = 0.0; var aa = 0.0; var bb = 0.0
        for (i in a.indices) { dot += a[i].toDouble() * b[i]; aa += a[i].toDouble() * a[i]; bb += b[i].toDouble() * b[i] }
        return if (aa > 0 && bb > 0) (dot / sqrt(aa * bb)).takeIf { it.isFinite() } ?: 0.0 else 0.0
    }
}
