package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.prompts.AppPrompts
import com.locusable.admh.appText
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.tools.JsonSchema
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object JournalAgent {
    suspend fun organize(context: Context, cutoff: Long, config: AiConfig, checkConfig: suspend () -> Unit,
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request) =
        JournalExtraction.organize(context,cutoff,config,checkConfig,request)

    fun parse(json: JSONObject, rows: List<MemorySegment>, pages: List<JournalPage>,
        existing: Map<String,JournalBlock> = emptyMap(), categories: List<JournalCategory> = emptyList(),
        memberships: Map<String,Map<String,String>> = emptyMap()) =
        JournalSubmission.parse(json,rows,pages,existing,categories,memberships)

    fun parsePageDescriptions(json: JSONObject, sources: List<MemorySegment>, drafts: List<EntryDraft>,
        pages: List<JournalPage>) = JournalSubmission.parsePageDescriptions(json,sources,drafts,pages)

    suspend fun finishDueDays(context: Context, checkConfig: suspend () -> Unit, now: ZonedDateTime,
        generate: (suspend (Context, List<JournalBlock>) -> String)? = null) =
        DailyJournal.finishDueDays(context,checkConfig,now,generate)

    suspend fun finishDay(context: Context, checkConfig: suspend () -> Unit, now: ZonedDateTime = ZonedDateTime.now(),
        generate: (suspend (Context, List<JournalBlock>) -> String)? = null) =
        DailyJournal.finishDay(context,checkConfig,now,generate)

    fun summaryTool(minBodyParagraphs: Int = 0) = DailyJournal.summaryTool(minBodyParagraphs)

    suspend fun writeSummary(day: MemoryDay, blocks: List<JournalBlock>,
        write: suspend (JSONArray, StructuredResultTool<String>) -> String) = DailyJournal.writeSummary(day,blocks,write)

    data class Answer(val text: String, val links: List<String>, val choices: List<String> = emptyList(),
        val confirmation: JournalProposal? = null, val autoApplyAllowed: Boolean = false, val deletion: Boolean = false,
        val appliedText: String? = null, val taskFailed: Boolean = false, val unchanged: Boolean = false)

    // The last task has already committed. This request has no action or lookup tools.
    suspend fun summarizeTasks(config: AiConfig, rows: List<JournalMessage>,
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request): String {
        val plan = requireNotNull(rows.first().plan)
        val question = rows.last()
        require(plan.finished && !plan.review && question.user && question.id == plan.questionId)
        val receipts = rows.filter { !it.user && it.plan?.questionId == plan.questionId && !it.plan.review }
        val results = plan.tasks.mapIndexed { index, task ->
            val status = plan.results[index]
            val receipt = if (status == ChatPlan.Result.SKIPPED) null else receipts.first {
                val step = requireNotNull(it.plan)
                step.results.lastIndex == index && step.results.last() == status && step.tasks[index] == task
            }
            JSONObject().put("number",index + 1).put("task",task)
                .put("status",status.name).put("result",receipt?.text).put("applied_action",receipt?.appliedAction)
        }
        val data = JSONObject().put("question",question.text).put("tasks",JSONArray(results))
        val tool = StructuredResultTool("summarize_tasks","根据整轮实际结果回答用户。",AppPrompts.Journal.taskSummary,
            JsonSchema.obj("covered_tasks" to JsonSchema.array(JSONObject().put("type","integer")),
                "summary" to JsonSchema.string())) { output ->
            val covered = output.getJSONArray("covered_tasks")
            require(List(covered.length(),covered::getInt).sorted() == (1..results.size).toList()) {
                "请纳入所有任务的结果，包括失败和跳过项，逐一填写对应编号。"
            }
            val summary = output.getString("summary").trim()
            require(ChatPlan.isSentence(summary)) { "请用一句自然的话总结整轮结果。" }
            fun String.normalized() = trim().trimEnd('。','!','！','.')
            val answers = receipts.map { it.text.normalized() }.distinct()
            require(answers.size == 1 && plan.skipped == 0 || summary.normalized() !in answers) {
                "请综合不同任务的结果，不能只复制其中一项。"
            }
            summary
        }
        return runTaskAgent(config, journalInput(data), tool, request = request, maxRequests = 2)
    }

    // With automation off, only an explicitly requested new note can skip manual confirmation.
    internal suspend fun checkNewNote(config: AiConfig, turn: JournalTurn, text: String,
        request: suspend (AiConfig, AiProfile, JSONObject) -> String): Boolean {
        require(!turn.autoApplyAtSend)
        val data = JSONObject().put("question", turn.question).put("task_number", turn.index + 1)
            .put("current", turn.current).put("clarification", turn.clarification).put("text", text)
        val check = StructuredResultTool("new_note_intent", "判断用户是否明确要求新增笔记。",
            AppPrompts.Journal.newNoteIntent, JsonSchema.obj(
                "task_number" to JSONObject().put("type", "integer"),
                "decision" to JsonSchema.string("explicit", "unclear", "not_requested"),
            )) { result ->
            require(result.getInt("task_number") == data.getInt("task_number"))
            result.getString("decision")
        }
        val decision = try {
            withTimeoutOrNull(15_000) {
                runTaskAgent(config, journalInput(data), check, request = request, maxRequests = 1)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        require(decision != "not_requested") { "当前请求未要求新增笔记，请按原话回答，不要提交 action_id。" }
        return decision == "explicit"
    }

    internal suspend fun allowRecordingPlace(config: AiConfig, scope: JSONObject,
        request: suspend (AiConfig,AiProfile,JSONObject) -> String): Boolean {
        val intent = StructuredResultTool("recording_place_intent","判断用户是否明确要求按录音所在地查询。",
            AppPrompts.Journal.recordingPlaceIntent,JsonSchema.obj("explicit" to JSONObject().put("type","boolean"))) {
            it.getBoolean("explicit")
        }
        return try {
            withTimeoutOrNull(15_000) {
                runTaskAgent(config,journalInput(scope),intent,request=request,maxRequests=1)
            } ?: throw IllegalArgumentException("录音位置查询意图核对超时")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw IllegalArgumentException("无法核对录音位置查询范围，未读取位置数据")
        }
    }

    suspend fun ask(context: Context, question: String, config: AiConfig,
        preview: (String) -> Unit = {},
        turn: JournalTurn = JournalTurn(question),
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = { settings, profile, body ->
            val stream = if (body.optString("_usage_purpose") == "background:answer_journal") {
                preview("")
                JournalAnswerStream(preview)
            } else null
            ResponsesClient.requestToolStream(settings, profile, body) { name, delta ->
                if (name == "answer_journal") stream?.append(delta)
            }
        },
        onPlan: () -> Unit = {},
        progress: (String) -> Unit): Answer = withContext(Dispatchers.IO) {
        require(question == turn.question && !turn.finished)
        turn.blockedBy?.let { number ->
            return@withContext Answer(appText(R.string.j_dependency_failed,number),emptyList(),taskFailed=true)
        }
        val read = mutableMapOf<String,JournalBlock>()
        val knownPages = mutableMapOf<String,JournalPage>()
        val details = mutableMapOf<String, JournalBlock>()
        val policy = JournalWritePolicy(turn,read,details) { row ->
            JournalStore.hasUniqueTitle(RecordingDatabase.get(context).readableDatabase, row)
        }
        val schema = JsonSchema.obj("answer" to JsonSchema.string().put("description","直接回答问题。涉及写入时只描述相关内容，不预告流程或声称成功。"),
            "applied_answer" to JsonSchema.string().put("description","有写入时必填。仅在写入成功后展示的完整回复，自然说明本项的实际结果。"),
            "links" to journalStrings(),
            "task_number" to JSONObject().put("type","integer").put("description","有任务清单时填当前 in_progress 项的 number"),
            "task_failed" to JSONObject().put("type","boolean").put("description","当前目标无法完成且未提交操作时为 true，正常查询无匹配不算失败。"),
            "action_id" to JsonSchema.string().put("description","当前任务的写入工具返回的操作编号"),
            "choices" to journalStrings(),required=listOf("answer","links"))
        val actions = JournalChangeTools(context,question,read,knownPages,progress)
        val lookup = JournalLookup()
        val tool = JournalSkills.result("answer_journal","提交当前任务的回答和相关记录。由应用执行并继续下一项，不向用户索要确认。",AppPrompts.Journal.answer,schema) { result ->
            val it = turn.sources.restore(result)
            val links = it.getJSONArray("links").journalIds()
            require(read.keys.containsAll(links) && it.getString("answer").isNotBlank())
            val choices = it.optJSONArray("choices")?.journalIds().orEmpty().filter { choice -> choice.length in 1..100 }.take(4)
            turn.validateAnswer(it,actions.unchanged,choices.isNotEmpty())
            val id = it.optString("action_id")
            require(id.isBlank() || choices.isEmpty())
            val appliedText = if (id.isNotBlank()) {
                it.optString("applied_answer").also { text ->
                    require(text.isNotBlank()) { "请在 applied_answer 中写出本项执行成功后给用户的答复。" }
                }
            } else null
            val failed = it.optBoolean("task_failed")
            if (!failed && choices.isEmpty()) lookup.validate(answering = id.isBlank() && !actions.unchanged)
            val confirmation = actions.select(id,clarifying=choices.isNotEmpty(),failed=failed)
            val answer = Answer(it.getString("answer"),links.toList(),choices,confirmation,
                appliedText = appliedText,
                taskFailed = failed, unchanged = actions.unchanged && confirmation == null && !failed)
            val note = confirmation?.newNoteText
            if (!turn.autoApplyAtSend && note != null) {
                answer.copy(autoApplyAllowed = checkNewNote(config, turn, note, request))
            } else policy.validate(id, answer)
        }
        val session = turn.session
        val inputs = session?.inputs.orEmpty()
        val recent = turn.history ?: ChatContext.load(context,turn.clarification ?: inputs.lastOrNull()?.text ?: question,
            inputs.map { it.id }).also { turn.history = it }
        val current = recent.current
        val now = turn.now ?: (current?.let { java.time.Instant.ofEpochMilli(it.at).atZone(java.time.ZoneId.systemDefault()) }
            ?: ZonedDateTime.now()).also { turn.now = it }
        val time = ConversationTime(now)
        val conversation = JSONObject().put("question", question)
            .put("auto_apply", turn.autoApplyAtSend).put("now", now.toString())
            .put("weekday",now.dayOfWeek.name).put("task_list", turn.state())
        val handlers = journalTools(context,time,read,details,knownPages,actions,turn,onPlan,
            authorizePlace = { scope -> allowRecordingPlace(config,scope.put("question",question),request) }, progress=progress)
        val catalog = JournalToolCatalog(policy.guard(handlers)) { progress(appText(it)) }
        val tools = turn.sources.tools(context,catalog.tools)
        if (inputs.size > 1) conversation.put("user_instructions",JSONArray(inputs.map {
            JSONObject().put("text",it.text).put("time",time.local(it.at))
        }))
        session?.replay(tools,lookup,conversation)?.let { visibleDetails ->
            details.keys.retainAll { turn.sources.blockCode(it) in visibleDetails }
        }
        if (conversation.has("recovered_reads")) conversation.put("active_range",time.describe(time.bounds()))
        runTaskAgent(config,recent.inputs(time,conversation),tool,request=request,maxRequests=16,
            compactInput={ recent.inputs(time,conversation,compact=true) },
            scope={ "${turn.planned}:${turn.size}:${time.scopeKey()}:${JournalStore.changes.value}:${MemoryStore.changes.value}" },
            onCompact={ call ->
                if (call.name in setOf("read_journal","read_todo","read_subtopic")) details.remove(turn.sources.restore(call.arguments,call.name).getString("id"))
            },
            tools=tools, availableTools={ lookup.available(catalog) },trace=session?.trace(context,turn),
            onToolResult=lookup::observe,
            batchReads=JournalToolRegistry.batchReads,recoverChat=true)
    }
}
