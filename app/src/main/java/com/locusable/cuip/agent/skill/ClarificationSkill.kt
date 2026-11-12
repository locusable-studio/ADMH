package com.locusable.cuip.agent.skill

import com.locusable.cuip.agent.IntakeReview
import com.locusable.cuip.agent.IntakeVerdict
import org.json.JSONObject

internal object ClarificationSkill {
    val outputSchema get() = SkillSchema.obj(
        "issue" to SkillSchema.string(*IntakeReview.issues.keys.filter { it != "none" }.toTypedArray()),
        "question" to SkillSchema.string())

    fun clarification(command: JSONObject): IntakeVerdict {
        SkillSchema.validate("clarify", outputSchema, command, "clarify")
        val question = command.getString("question").trim()
        if (question.isBlank() || question.length > 300)
            throw SkillFailure("clarify", "question", "澄清必须是1到300字的具体问题")
        return IntakeVerdict("clarify", command.getString("issue"), question, question)
    }
}
