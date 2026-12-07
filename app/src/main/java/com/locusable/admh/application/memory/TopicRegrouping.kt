package com.locusable.admh.application.memory

import android.content.Context
import androidx.work.ExistingWorkPolicy
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.memory.SUMMARY_BATCH_MAX_ROWS
import com.locusable.admh.domain.memory.SUMMARY_BATCH_MAX_CHARACTERS
import com.locusable.admh.domain.memory.TOPIC_CONTINUATION_LIMIT
import com.locusable.admh.domain.memory.TOPIC_SILENCE_MILLIS
import com.locusable.admh.domain.memory.TopicBatch
import com.locusable.admh.domain.memory.TopicContinuation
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
            val recent = drafts.mapNotNull { prior ->
                val priorRows = prior.sources.map(byId::getValue)
                val first = priorRows.first()
                val end = priorRows.maxOf { it.endedAt }
                if (batchRows.first().startedAt - end >= TOPIC_SILENCE_MILLIS) null
                else TopicContinuation(MemoryTopic(first.id, "", "", first.startedAt, end, 1,
                    provisionalTitle = prior.provisionalTitle), (priorRows.take(3) + priorRows.takeLast(12)).distinctBy { it.id })
            }.sortedByDescending { it.topic.endedAt }.take(TOPIC_CONTINUATION_LIMIT)
            val earliestTail = recent.minOfOrNull { positions.getValue(it.evidence.last().id) }
            val intervening = if (earliestTail == null) emptyList() else rows.subList(earliestTail + 1, offset)
            val complete = intervening.size <= SUMMARY_BATCH_MAX_ROWS &&
                intervening.sumOf { it.text.length.toLong() } <= SUMMARY_BATCH_MAX_CHARACTERS
            val interveningContext = if (complete) intervening else
                (intervening.take(12) + intervening.takeLast(12)).distinctBy { it.id }.map { it.copy(text = it.text.take(500)) }
            val result = TopicPartitionSkill.partition(
                TopicBatch(batchRows, recent, interveningContext, complete), config,
                execution = com.locusable.admh.application.agent.TaskExecution(commit = { _, _ -> }))
            result.topics.forEach { draft ->
                val continuation = draft.continuationId
                if (continuation == null) {
                    drafts.add(draft)
                } else {
                    val index = drafts.indexOfFirst { it.sources.first() == continuation }
                    val prior = drafts[index]
                    drafts[index] = draft.copy(sources = prior.sources + draft.sources, continuationId = null)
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
