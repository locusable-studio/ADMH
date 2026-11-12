package com.locusable.cuip.ai

import com.locusable.cuip.agent.IntakeReview
import com.locusable.cuip.agent.IntakeVerdict
import com.locusable.cuip.agent.skill.ResolveIntentSkill
import com.locusable.cuip.agent.skill.ReviewCompletionSkill
import com.locusable.cuip.domain.memory.CardMemory
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

internal object IntakeCompletionReview {
    suspend fun evaluate(general: AiConfig, decision: AiConfig, source: String, drafts: List<JSONObject>,
        createdAt: Long, zone: String, memories: List<CardMemory>, history: JSONArray, turns: JSONArray? = null,
        call: suspend (AiConfig, AiProfile, JSONObject) -> String = ResponsesClient::request): IntakeVerdict {
        val decisionRequest = IntakeReviewProtocol.request(decision, source, drafts, createdAt, zone, memories)
        val state = JSONObject(decisionRequest.getString("state")).put("conversation", history).put("turns", turns)
        suspend fun assess(resolve: Boolean = false): IntakeVerdict {
            val request = JSONObject().put("model", general.model.trim()).put("store", false)
                .put("instructions", ResolveIntentSkill.instructions + "\n" + ReviewCompletionSkill.reviewInstructions + "\n" +
                    "独立核对用户原文、整个会话、召回卡片和当前草稿。创建待办必须先明确提醒日期及具体时刻，不能把缺少提醒时间的草稿作为已完成卡片。更新时间时，原卡片中已知而未要求改变的部分可保留；createdAt只是录入时间，不是原提醒时间。信息已提供但提取错误选continue并给出字段级修复反馈；确实缺少信息才clarify，仅追问缺失部分。不要重复追问已明确的信息。输出JSON，结构：${ReviewCompletionSkill.outputSchema}。feedback说明事实依据和修复要求，question只在clarify时填写一句具体追问；complete的issue为none。")
                .put("input", state.toString())
            if (resolve) request.put("instructions", request.getString("instructions") + "\n两次独立审核意见不同。依据用户原文和实际字段裁决，不能仅因另一模型否决就制造遗漏。可选complete、continue、clarify；feedback具体指出依据或待修复字段。这是本轮最终语义判断。")
            AgentOutputFormat.apply(general, request, "card_review", ReviewCompletionSkill.outputSchema)
            val value = JSONObject(ContentAnalysis.outputText(call(general, AiProfile.GENERAL, request)))
            val verdict = IntakeVerdict(value.getString("completion"), value.getString("issue"),
                value.getString("feedback"), value.getString("question").trim())
            require(verdict.completion in setOf("complete", "continue", "clarify") && verdict.issue in IntakeReview.issues)
            require((verdict.completion == "complete") == (verdict.issue == "none"))
            require(verdict.detail.length <= 1200 && verdict.question.length <= 300)
            require(verdict.completion != "clarify" || verdict.question.isNotBlank())
            return verdict
        }
        val (assessment, verified) = coroutineScope {
            val generalReview = async { assess() }
            val decisionReview = async {
                decisionRequest.put("state", state.toString())
                IntakeReviewProtocol.parse(call(decision, AiProfile.JEV, decisionRequest))
            }
            generalReview.await() to decisionReview.await()
        }
        if (assessment.completion == verified.completion && assessment.issue == verified.issue) return assessment
        state.put("generalAssessment", assessment.toJson()).put("decisionReview", verified.toJson())
        return assess(resolve = true)
    }
}
