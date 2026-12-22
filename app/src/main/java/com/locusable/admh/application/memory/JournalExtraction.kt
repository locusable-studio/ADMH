package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.prompts.AppPrompts
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.OutputLimitException
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.domain.memory.journalInterval
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.agent.TaskCheckpoint
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal object JournalExtraction {
    suspend fun organize(context: Context, cutoff: Long, config: AiConfig, checkConfig: suspend () -> Unit,
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request): Boolean {
        val selectedAt = System.currentTimeMillis()
        val (queued,limit,level) = SessionStore.read(context) { db ->
            val waiting = JournalStore.pending(db,cutoff,JournalWork.BATCH_LIMIT,selectedAt)
            val rows = waiting.take(JournalWork.readyPrefix(db,waiting,selectedAt))
            val first = rows.firstOrNull() ?: return@read null
            Triple(rows,JournalWork.batchSize(db,first.id,rows.size),JournalWork.contextLevel(db,first.id))
        } ?: return true
        val firstAt = queued.first().startedAt
        val zone = java.time.ZoneId.systemDefault()
        val (start,end) = journalInterval(firstAt,zone)
        val available = queued.takeWhile { it.startedAt < end }
        val windowEnd = available.last().startedAt
        // During replay start a new batch at an existing event, so its sources can be matched
        // without showing later events to earlier batches.
        val nextEvent = if (windowEnd <= firstAt) null else SessionStore.read(context) { db ->
            JournalStore.blocks(db,firstAt + 1,windowEnd + 1,limit=1,ascending=true,recordedOnly=true)
                .firstOrNull()?.at
        }
        val pending = available.takeWhile { nextEvent == null || it.startedAt < nextEvent }
        val count = minOf(limit,pending.size)
        // A replay may include locally filtered rows. Acknowledge the exact ordered prefix,
        // but never use those rows as model input, evidence or a reason to wait for speaker matching.
        val localOnly = pending.takeWhile { !it.eligibleForAi }
        if (localOnly.isNotEmpty()) {
            checkConfig()
            JournalStore.commit(context,localOnly,emptyList())
            return false
        }
        val eligible = pending.take(count).filter { it.eligibleForAi }
        if (selectedAt - eligible.first().endedAt < JournalWork.RETRY_MILLIS &&
            com.locusable.admh.speaker.MemorySpeakerJobs.awaitingMatches(context,eligible)) throw SpeakerBatchPending()
        val (preceding,carried) = SessionStore.readSnapshot(context) { db ->
            val first = pending.first()
            val previous = MemoryStore.neighbors(db,first,cutoff).takeWhile { it.id != first.id }
                .filter { it.text.length <= 500 }
            previous to JournalEvents.carried(db,start,first)
        }
        val window = pending.map { it.id }
        var budget = HistoryBudget.entries[level.coerceIn(0, HistoryBudget.MINIMAL.level)]
        var selectedHistory = false
        var querySize = 0
        var queries = emptyList<FloatArray>()
        val candidates = mutableSetOf<String>()
        processSummaryPrefix(count, reduceContext = {
            val next = HistoryBudget.entries.getOrNull(budget.ordinal + 1) ?: return@processSummaryPrefix false
            checkConfig()
            JournalWork.rememberContextLevel(context,window.first(),next.level)
            budget = next
            true
        }, onSingleLimit = { error ->
            checkConfig()
            JournalStore.deferSegment(context, pending.first().id, error.javaClass.simpleName)
        }, onReduce = { size ->
            if (selectedHistory) budget = HistoryBudget.FULL
            JournalWork.rememberSize(context,window,size)
        }, onInvalid = { size ->
            budget = HistoryBudget.FULL
            // Carry the failed range forward across unrelated successes. The next
            // untouched part gets a smaller trial, without retrying the same input.
            JournalWork.rememberSize(context,window.drop(1),size/2)
            JournalWork.rememberSize(context,window.take(1),1)
        }) { size ->
            val prefix = pending.take(size)
            val rows = if (size == count) eligible else prefix.filter { it.eligibleForAi }
            val carriedRows = carried
            val previous = if (budget == HistoryBudget.FULL) preceding else preceding.takeLast(1)
            val material = rows + carriedRows
            val transcript = material.joinToString("\n") { entityText(it.text) }
            if (querySize != size) {
                queries = JournalRecall.queries(context,carriedRows + rows)
                querySize = size
            }
            val (catalog,categories,history) = SessionStore.readSnapshot(context) { db ->
                Triple(JournalStore.entityCatalog(db),JournalCategories.list(db),JournalContext.select(db,start,firstAt,queries,budget))
            }
            val precedingIds = previous.mapTo(hashSetOf()) { it.id }
            val adjacent = history.existing.values.filter { history.lastSources[it.id]?.id in precedingIds }
                .flatMap { it.pages }.distinct()
            val pages = catalog.select(transcript,semantic=JournalVectors.fuse(adjacent,history.recalledPages),limit=budget.pageLimit)
            val refs = SessionStore.readSnapshot(context) { db ->
                JournalInput(db,rows,history,pages,categories,zone,carriedRows,previous)
            }
            selectedHistory = history.existing.isNotEmpty() || preceding.isNotEmpty() || pages.isNotEmpty()
            val preferences = ConversationMemory.read(context).text
            val checkpoint = TaskCheckpoint(context)
            val fragments = rows.singleOrNull()?.let { JournalFragments(it,level - HistoryBudget.MINIMAL.level) }
            var result: Submission? = null
            val lookup = EntityLookup(catalog,pages)
            do {
                val divided = fragments?.divided == true
                val current = if (divided) listOf(checkNotNull(fragments).current()) else rows
                if (!current.first().eligibleForAi) {
                    checkNotNull(fragments).advance()
                    continue
                }
                val batch = refs.transcripts(history.prior(refs),previous,current)
                if (divided) batch.put("fragment",checkNotNull(fragments).describe(result?.raw.orEmpty()))
                val payload = journalInput(refs.settings(preferences),refs.catalog(pages),batch)
                val tool = submission(history,refs,current,carriedRows,pages,categories,lookup,
                    if (divided) mutableSetOf() else candidates,result,divided)
                try {
                    result = checkpoint.run(config,payload,tool,refs.binding()) { checked ->
                        checkConfig()
                        withTimeoutOrNull(105_000L) {
                            runTaskAgent(config,payload,checked,request=request,maxRequests=2,background=true,
                                outputTokens=budget.outputTokens)
                        } ?: throw java.net.SocketTimeoutException("Journal extraction timed out")
                    }
                    fragments?.advance()
                } catch (error: Exception) {
                    if (!error.isMemorySizeLimit() || fragments == null ||
                        (budget != HistoryBudget.MINIMAL && error !is OutputLimitException) ||
                        !fragments.shrink()) throw error
                    if (result == null && budget == HistoryBudget.MINIMAL) {
                        JournalWork.rememberContextLevel(context,window.first(),budget.level + fragments.depth)
                    }
                }
            } while (fragments != null && !fragments.finished)
            checkConfig()
            val complete = result ?: Submission(emptyList(),emptyList(),emptyMap(),EventBatch(carried))
            JournalStore.commit(context,prefix,complete.drafts,complete.descriptions,catalog,categories,complete.batch)
            checkpoint.clear()
        }
        return false
    }

    private data class Submission(val raw: List<EntryDraft>, val drafts: List<EntryDraft>, val descriptions: Map<String,String>,
        val batch: EventBatch)

    private fun submission(history: JournalContext, refs: JournalInput, rows: List<MemorySegment>,
        carried: List<MemorySegment>, pages: List<JournalPage>, categories: List<JournalCategory>,
        entities: EntityLookup, candidates: MutableSet<String>, earlier: Submission?, divided: Boolean): StructuredResultTool<Submission> {
        val material = rows + carried
        var submittedEvents = rows.any { it.id in candidates }
        return JournalSkills.result("organize_journal",
            "一次提交事件、议题、续接和直接前文。每个议题都要填 related。没有值得保留的新信息时 events 和 page_descriptions 均为空数组。",
            AppPrompts.Journal.organize,JournalSubmission.organizationSchema(),onSubmission = { args ->
                args.optJSONArray("events")?.let { events ->
                    require(!submittedEvents || events.length() > 0) { "纠正结构时须保留已有候选记录" }
                    if (events.length() > 0) {
                        candidates.addAll(refs.citedSources(events))
                        submittedEvents = true
                    }
                }
            }) {
            val restored = refs.restore(it)
            val parsed = JournalSubmission.parse(restored,material,pages,history.existing,categories,history.memberships,
                earlier?.raw.orEmpty(),refs::existingBlock)
            val next = entities.resolve(parsed)
            val drafts = if (earlier == null) next else entities.resolve(JournalFragments.combine(earlier.raw,next))
            val missing = candidates.intersect(rows.map { it.id }.toSet()) - parsed.flatMap { it.sources }.toSet()
            val requested = restored.optJSONArray("carry")?.journalIds().orEmpty()
            val held = (earlier?.batch?.hold.orEmpty() + requested + missing) - drafts.flatMap { it.sources }.toSet()
            require(requested.none { id -> next.any { id in it.sources } })
            require(held.size <= 6) { "请保留原提交中有直接依据的记录" }
            require(held.all { id -> rows.any { it.id == id } && drafts.none { id in it.sources } })
            require(drafts.all { draft ->
                listOfNotNull(draft.mergeInto,draft.existingRoot).all(history::editable)
            }) { "只读和跨日记录只能用 related 关联" }
            require(next.none { it.change.replace && (divided || it.mergeInto?.let(history::truncated) == true) }) {
                "节选不能覆盖全文，改为补充具体变化"
            }
            if (next.isEmpty()) require(restored.getJSONArray("page_descriptions").length()==0)
            val descriptions = earlier?.descriptions.orEmpty() + JournalSubmission.parsePageDescriptions(restored,material,next,pages)
            if (missing.isNotEmpty()) refs.saveCarry(it,held)
            Submission(drafts,
                EventPlanner.plan(drafts,rows,history.states),
                descriptions,EventBatch(carried,held,history.families,history.memberships))
        }
    }
}
