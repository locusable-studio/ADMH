package com.locusable.admh.application.memory

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkerParameters
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.TaskCheckpoint
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.data.memory.BlockLink
import com.locusable.admh.data.memory.JournalWork
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.memory.BlockLinks
import com.locusable.admh.data.memory.MemoryVectors
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalId
import com.locusable.admh.data.memory.MAX_AUTO_LINKS
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.prompts.AppPrompts
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import com.locusable.admh.work.WorkQueue
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

class BlockLinkWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context,params) {
    companion object {
        fun enqueue(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
            WorkQueue.enqueue<BlockLinkWorker>(context,"journal-links",policy,network=true)
        }
    }

    override suspend fun doWork(): Result = runMemoryAgentWork(applicationContext,"JournalLinks", {
        enqueue(applicationContext,ExistingWorkPolicy.APPEND_OR_REPLACE)
    }) { config, check ->
        drainMemoryBatches { BlockLinker.run(applicationContext,config,check) }
    }
}

internal object BlockLinker {
    private const val batchSize = 12
    private fun blockId() = JsonSchema.string().put("minLength",2)

    internal fun tool(ids: Map<String,String>, candidates: Map<String,List<String>>): StructuredResultTool<Set<BlockLink>> {
        val decision = JsonSchema.obj("source" to blockId(),"targets" to JsonSchema.array(blockId()).put("maxItems",MAX_AUTO_LINKS))
        val schema = JsonSchema.obj("links" to JsonSchema.array(decision)
            .put("minItems",1).put("maxItems",batchSize))
        return StructuredResultTool("link_blocks","逐条提交有直接依据的前文编号，每条最多三项，未关联填 []。",
            AppPrompts.Journal.linkBlocks,schema) { args ->
            val rows = args.getJSONArray("links")
            require(rows.length() == candidates.size) { "必须逐项核对所有 source" }
            val seen = hashSetOf<String>()
            buildSet {
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    val source = requireNotNull(ids[row.getString("source")])
                    require(seen.add(source) && source in candidates) { "source 编号无效或重复" }
                    val targets = row.getJSONArray("targets")
                    require(targets.length() <= MAX_AUTO_LINKS)
                    for (j in 0 until targets.length()) {
                        val target = requireNotNull(ids[targets.getString(j)])
                        require(target in candidates.getValue(source) && add(BlockLink(source,target))) {
                            "只可选择该 source 对应的 targets，不能重复"
                        }
                    }
                }
            }
        }
    }

    private fun entry(code: String, block: JournalBlock, full: Boolean): JSONObject {
        val time = Instant.ofEpochMilli(block.at).atZone(ZoneId.systemDefault()).toLocalDateTime()
        fun excerpt(text: String, limit: Int) = if (full || text.length <= limit) text else
            text.take(limit/2).dropLastWhile(Char::isHighSurrogate) + "…" + text.takeLast(limit/2).dropWhile(Char::isLowSurrogate)
        return JSONObject().put("id",code).put("time",time.toString()).put("kind",block.kind)
            .put("title",excerpt(block.title,160)).put("body",excerpt(block.body,320))
            .put("done",block.done)
    }

    suspend fun run(context: Context, config: AiConfig, checkConfig: suspend () -> Unit,
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request): Boolean {
        val batch = SessionStore.readSnapshot(context) { BlockLinks.next(it,batchSize,MemoryVectors.enabled(context)) } ?: return true
        val checkpoint = TaskCheckpoint(context)
        val groups = batch.candidates.groupBy({ it.source },{ it.target }).entries.toList()
        val selected = mutableSetOf<BlockLink>()
        var start = 0
        var limit = batchSize
        while (start < groups.size) {
            var blocked = false
            processSummaryPrefix(minOf(limit,groups.size-start), onSingleLimit = {
                checkConfig()
                SessionStore.locked(context) { db -> db.inTransaction {
                    val now = System.currentTimeMillis()
                    val failed = groups[start]
                    for (id in batch.pending) {
                        if (id == failed.key || id in failed.value) JournalWork.defer(this,"link/$id",now)
                    }
                } }
                blocked = true
            }, onReduce = { limit = it }, onInvalid = { limit = it / 2 }) { count ->
                checkConfig()
                val candidates = groups.subList(start,start+count).associate { it.toPair() }
                val ids = (candidates.keys + candidates.values.flatten()).sortedWith(
                    compareBy<String> { batch.blocks.getValue(it).at }.thenBy { it })
                val numbers = SessionStore.read(context) { JournalId.BLOCK.codes(it,ids) }
                check(numbers.size == ids.size) { "Link candidates changed" }
                val byCode = numbers.entries.associate { (id,code) -> code to id }
                val columns = listOf("id","time","kind","title","body","done")
                val input = JSONObject().put("columns",JSONArray(columns)).put("blocks",JSONArray(ids.map { id ->
                    val record = entry(numbers.getValue(id),batch.blocks.getValue(id),false)
                    JSONArray(columns.map(record::get))
                })).put("candidates",JSONArray(candidates.map { (source,targets) ->
                    JSONObject().put("source",numbers.getValue(source)).put("targets",JSONArray(targets.map(numbers::getValue)))
                }))
                val payload = JSONArray().put(JSONObject().put("role","user").put("content",input.toString()))
                val read = ToolDefinition(JsonSchema.obj("id" to blockId()), "按本次 blocks 编号核对完整记录。") {
                    val code = it.getString("id")
                    val id = requireNotNull(byCode[code]) { "请输入本次 blocks 中的编号" }
                    entry(code,batch.blocks.getValue(id),true)
                }
                val binding = JSONArray(ids.map { id ->
                    val block = batch.blocks.getValue(id)
                    JSONArray().put(id).put(block.revision).put(block.parent).put(block.body)
                        .put(block.title).put(block.done).put(JSONArray(block.pages.sorted()))
                })
                selected += checkpoint.run(config,payload,tool(byCode,candidates),binding.toString()) { checked ->
                    runTaskAgent(config,payload,checked,request=request,tools=mapOf("read_journal" to read),background=true)
                }
                start += count
            }
            if (blocked) return false
        }
        checkConfig()
        val committed = BlockLinks.commit(context,batch,selected)
        checkpoint.clear()
        return !committed
    }
}
