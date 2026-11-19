package com.locusable.admh.ui.assistant

import android.os.Bundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.conversation.ClarificationPrompt
import com.locusable.admh.domain.conversation.QuestionReply
import com.locusable.admh.ui.components.AppTextField

private val replySaver = listSaver<List<QuestionReply>, Bundle>(
    save = { replies ->
        replies.map { reply ->
            Bundle().apply {
                putStringArrayList("selected", ArrayList(reply.selected))
                putString("custom", reply.custom)
                putBoolean("skipped", reply.skipped)
            }
        }
    },
    restore = { replies ->
        replies.map { QuestionReply(it.getStringArrayList("selected").orEmpty(), it.getString("custom").orEmpty(), it.getBoolean("skipped")) }
    },
)

@Composable
internal fun ClarificationCard(prompt: ClarificationPrompt, enabled: Boolean, onSubmit: (List<QuestionReply>) -> Unit) {
    var page by rememberSaveable(prompt.id) { mutableIntStateOf(0) }
    var answers by rememberSaveable(prompt.id, stateSaver = replySaver) {
        mutableStateOf(List(prompt.questions.size) { QuestionReply() })
    }
    val question = prompt.questions[page]
    val answer = answers[page]
    val last = page == prompt.questions.lastIndex
    fun update(reply: QuestionReply): List<QuestionReply> {
        val next = answers.toMutableList().apply { set(page, reply) }.toList()
        answers = next
        return next
    }
    fun submit(replies: List<QuestionReply>) {
        val pending = replies.indexOfFirst { !it.skipped && it.selected.isEmpty() && it.custom.isBlank() }
        if (pending >= 0) page = pending else onSubmit(replies)
    }
    OutlinedCard(Modifier.fillMaxWidth().testTag("clarification-card")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (prompt.questions.size > 1) {
                Text(appText(R.string.question_position, page + 1, prompt.questions.size), style = MaterialTheme.typography.labelMedium)
            }
            key(page) {
                Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(question.question, style = MaterialTheme.typography.titleSmall)
                    if (question.detail.isNotBlank()) {
                        ConversationMessageText(question.detail, fromUser = false, style = MaterialTheme.typography.bodyMedium)
                    }
                    question.options.forEach { option ->
                        FilterChip(
                            selected = option in answer.selected,
                            enabled = enabled,
                            onClick = {
                                if (question.multiple) {
                                    val selected = if (option in answer.selected) answer.selected - option else answer.selected + option
                                    update(answer.copy(selected = selected, skipped = false))
                                } else {
                                    val next = update(QuestionReply(selected = listOf(option)))
                                    if (last) submit(next) else page++
                                }
                            },
                            label = { Text(option) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    AppTextField(
                        value = answer.custom,
                        onValueChange = { text ->
                            if (enabled && text.length <= 1000) {
                                update(QuestionReply(if (question.multiple) answer.selected else emptyList(), text))
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("clarification-custom"),
                        placeholder = { Text(appText(R.string.question_custom)) },
                        maxLines = 3,
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)) {
                if (page > 0) TextButton(onClick = { page-- }, enabled = enabled) { Text(appText(R.string.question_previous)) }
                TextButton(onClick = {
                    val next = update(QuestionReply(skipped = true))
                    if (last) submit(next) else page++
                }, enabled = enabled && !answer.skipped) { Text(appText(R.string.question_skip)) }
                Button(onClick = { if (last) submit(answers) else page++ },
                    enabled = enabled && (answer.skipped || answer.selected.isNotEmpty() || answer.custom.isNotBlank())) {
                    Text(appText(if (last) R.string.question_submit else R.string.question_next))
                }
            }
        }
    }
}
