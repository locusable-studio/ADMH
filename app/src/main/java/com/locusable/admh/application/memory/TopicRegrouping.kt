package com.locusable.admh.application.memory

import android.content.Context
import androidx.work.ExistingWorkPolicy
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.memory.SUMMARY_BATCH_MAX_ROWS
import com.locusable.admh.domain.memory.SUMMARY_BATCH_MAX_CHARACTERS
import com.locusable.admh.domain.memory.TOPIC_SILENCE_MILLIS
import com.locusable.admh.domain.memory.TopicBatch
import com.locusable.admh.domain.memory.TopicDraft

internal object TopicRegrouping {
    suspend fun regroup(context: Context, original: MemoryTopic): Int {
        check(AiSettings.ready(context))
        val settingsRevision = AiSettings.changes.value
        val config = AiSettings.load(context)
        val rows = MemoryTopics.regroupSources(context, original)
        val byId = rows.associateBy { it.id }
        val positions = rows.mapIndexed { index, row -> row.id to index }.toMap()
        val drafts = mutableListOf<TopicDraft>()
        var offset = 0
        while (offset < rows.size) {
            check(settingsRevision == AiSettings.changes.value)
            var characters = 0L
            val batchRows = rows.subList(offset, minOf(rows.size, offset + SUMMARY_BATCH_MAX_ROWS)).takeWhile { row ->
                val fits = characters == 0L || characters + row.text.length <= SUMMARY_BATCH_MAX_CHARACTERS
                if (fits) characters += row.text.length
                fits
            }
            val prior = drafts.lastOrNull()
            val priorRows = prior?.sources.orEmpty().map(byId::getValue)
            val previous = priorRows.lastOrNull()?.let { last ->
                val end = priorRows.maxOf { it.endedAt }
                if (batchRows.first().startedAt - end >= TOPIC_SILENCE_MILLIS) null
                else MemoryTopic(last.id, "", "", priorRows.first().startedAt, end, 1,
                    provisionalTitle = checkNotNull(prior).provisionalTitle)
            }
            val evidence = if (previous == null) emptyList() else (priorRows.take(3) + priorRows.takeLast(12)).distinctBy { it.id }
            val intervening = if (previous == null) emptyList() else
                rows.subList(positions.getValue(priorRows.last().id) + 1, offset)
            val complete = intervening.size <= SUMMARY_BATCH_MAX_ROWS &&
                intervening.sumOf { it.text.length.toLong() } <= SUMMARY_BATCH_MAX_CHARACTERS
            val interveningContext = if (complete) intervening else
                (intervening.take(12) + intervening.takeLast(12)).distinctBy { it.id }.map { it.copy(text = it.text.take(500)) }
            val result = TopicPartitionSkill.partition(
                TopicBatch(batchRows, previous, evidence, interveningContext, complete), config,
                execution = com.locusable.admh.application.agent.TaskExecution(commit = { _, _ -> }))
            result.topics.forEach { draft ->
                if (draft.continues) {
                    val last = drafts.removeAt(drafts.lastIndex)
                    drafts.add(draft.copy(sources = last.sources + draft.sources, continues = false))
                } else {
                    drafts.add(draft)
                }
            }
            offset += batchRows.size
        }
        if (drafts.size < 2) return 0
        check(settingsRevision == AiSettings.changes.value && AiSettings.ready(context))
        MemoryTopics.commitRegroup(context, original, rows, drafts)
        TopicSummaryWorker.enqueue(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return drafts.size
    }
}
