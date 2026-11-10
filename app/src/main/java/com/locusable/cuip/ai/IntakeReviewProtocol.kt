package com.locusable.cuip.ai

import com.locusable.cuip.agent.IntakeReview
import com.locusable.cuip.agent.IntakeVerdict
import com.locusable.cuip.agent.skill.ResolveIntentSkill
import com.locusable.cuip.agent.skill.ReviewCompletionSkill
import com.locusable.cuip.domain.memory.CardMemory
import org.json.JSONArray
import org.json.JSONObject

internal object IntakeReviewProtocol {
    fun request(config: AiConfig, source: String, drafts: List<JSONObject>, createdAt: Long, zone: String,
        memories: List<CardMemory> = emptyList()): JSONObject = JSONObject()
        .put("model", config.model.trim())
        .put("state", JSONObject().put("source", source).put("drafts", JSONArray(drafts))
            .put("createdAt", java.time.Instant.ofEpochMilli(createdAt).atZone(java.time.ZoneId.of(zone)).toString())
            .apply { if (memories.isNotEmpty()) put("recalledCards", JSONArray(memories.map(CardMemory::toJson))) }.toString())
        .put("questions", JSONObject()
            .put("completion", JSONObject().put("type", "choice")
                .put("instructions", ResolveIntentSkill.instructions + "\n" + ReviewCompletionSkill.reviewInstructions)
                .put("criteria", JSONObject()
                    .put("complete", "语义表达完整、事项拆分合理、类别和字段正确，无需进一步处理，可以保存")
                    .put("continue", "原文已提供所需信息，草稿存在可通过重新拆分、分类或提取修复的问题")
                    .put("clarify", "原文缺少必要信息或存在无法消除的歧义，继续推理无法可靠解决，需要用户补充")))
            .put("issue", JSONObject().put("type", "choice")
                .put("instructions", "选择验收发现的首要问题；completion 为 complete 时必须选 none，其他情况不得选 none。")
                .put("criteria", JSONObject(IntakeReview.issues))))

    fun parse(body: String): IntakeVerdict {
        val answers = JSONObject(body).getJSONObject("answers")
        fun choice(key: String): String {
            val answer = answers.getJSONObject(key)
            require(!answer.has("type") || answer.getString("type") == "choice")
            return answer.getString("choice")
        }
        val result = IntakeVerdict(choice("completion"), choice("issue"))
        require(result.completion in setOf("complete", "continue", "clarify") && result.issue in IntakeReview.issues)
        require((result.completion == "complete") == (result.issue == "none")) { "验收结论与问题类型不一致" }
        return result
    }

}
