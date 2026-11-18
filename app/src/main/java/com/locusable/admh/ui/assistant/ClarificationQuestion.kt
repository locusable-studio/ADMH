package com.locusable.admh.ui.assistant

import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.application.intake.IntakeReview

internal fun clarificationQuestion(issue: String): String {
    if (issue.isNotBlank() && issue !in IntakeReview.issues) return issue
    return appText(when (issue) {
    "time" -> R.string.conversation_question_time
    "amount" -> R.string.conversation_question_amount
    "reference" -> R.string.conversation_question_reference
    else -> R.string.conversation_question_other
})
}
