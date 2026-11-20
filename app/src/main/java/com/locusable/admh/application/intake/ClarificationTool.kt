package com.locusable.admh.application.intake


import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolValidationException
import org.json.JSONObject

internal object ClarificationTool {
    val outputSchema get() = JsonSchema.obj(
        "issue" to JsonSchema.string(*IntakeReview.issues.keys.filter { it != "none" }.toTypedArray()),
        "question" to JsonSchema.string())

    fun clarification(command: JSONObject): IntakeVerdict {
        JsonSchema.validate("clarify", outputSchema, command, "clarify")
        val question = command.getString("question").trim()
        if (question.isBlank() || question.length > 300)
            throw ToolValidationException("clarify", "question", "澄清必须是1到300字的具体问题")
        return IntakeVerdict("clarify", command.getString("issue"), question, question)
    }
}
