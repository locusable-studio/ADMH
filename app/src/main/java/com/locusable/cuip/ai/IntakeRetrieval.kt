package com.locusable.cuip.ai

import android.content.Context
import com.locusable.cuip.speech.ContentVectors
import com.locusable.cuip.data.ContentIndex
import com.locusable.cuip.data.RecordingStore
import com.locusable.cuip.symbols.SymbolMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

internal object IntakeRetrieval {
    suspend fun search(context: Context, query: String, excludeId: String): List<CardMemory> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext RecordingStore.list(context)
            .filter { it.id != excludeId && !it.archived && it.intakeComplete }.take(5)
            .map { CardMemory(it.id, it.revision, ContentVectors.source(it).take(1200), it.category, it.createdAt) }
        val (lexical, vectorRecords) = RecordingStore.indexedSearch(context, query, excludeId)
        val vector = if (vectorRecords.isEmpty()) null else try { SymbolMatcher.embedContent(context, query) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { null }
            catch (_: LinkageError) { null }
        val semantic = if (vector == null) emptyList() else vectorRecords.mapNotNull { record ->
            ContentVectors.read(java.io.File(context.filesDir, "recordings/${record.id}.vector"), record.fingerprint)?.let { record.id to cosine(vector, it) }
        }.filter { it.second > 0.0 }.sortedByDescending { it.second }
        val scores = mutableMapOf<String, Double>()
        for (ranking in listOf(lexical.map { it.id }, semantic.map { it.first })) {
            ranking.take(20).forEachIndexed { index, id -> scores[id] = (scores[id] ?: 0.0) + 1.0 / (60 + index + 1) }
        }
        val byId = (lexical + vectorRecords).associateBy { it.id }
        buildList {
            for ((id, _) in scores.entries.sortedByDescending { it.value }) {
                if (size >= 5) break
                val record = RecordingStore.get(context, id) ?: continue
                if (record.archived || !record.intakeComplete || ContentVectors.fingerprint(record) != byId.getValue(id).fingerprint) continue
                add(CardMemory(id, record.revision, ContentVectors.source(record).take(1200),
                    record.category, record.createdAt,
                    record.items.filterNot { it.archived }.map { it.name }.take(20),
                    record.ledgerEntry?.people.orEmpty(), record.ledgerEntry?.items.orEmpty()))
            }
        }
    }

    internal fun terms(query: String): Set<String> = ContentIndex.terms(query)

    internal fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.size != b.size || a.isEmpty()) return 0.0
        var dot = 0.0; var aa = 0.0; var bb = 0.0
        for (i in a.indices) { dot += a[i].toDouble() * b[i]; aa += a[i].toDouble() * a[i]; bb += b[i].toDouble() * b[i] }
        return if (aa > 0 && bb > 0) (dot / sqrt(aa * bb)).takeIf { it.isFinite() } ?: 0.0 else 0.0
    }
}
