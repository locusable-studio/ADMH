package com.locusable.admh.ui.assistant

import android.os.Bundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.conversation.ClarificationPrompt
import com.locusable.admh.domain.conversation.QuestionReply
import com.locusable.admh.ui.components.AppShapes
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
internal fun ClarificationCard(
    prompt: ClarificationPrompt,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onSubmit: (List<QuestionReply>) -> Unit,
) {
    var page by rememberSaveable(prompt.id) { mutableIntStateOf(0) }
    var answers by rememberSaveable(prompt.id, stateSaver = replySaver) {
        mutableStateOf(List(prompt.questions.size) { QuestionReply() })
    }
    val question = prompt.questions[page]
    val answer = answers[page]
    val last = page == prompt.questions.lastIndex
    fun update(reply: QuestionReply) {
        answers = answers.toMutableList().apply { set(page, reply) }
    }
    Card(
        modifier.fillMaxWidth().testTag("clarification-card"),
        shape = AppShapes.container,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (prompt.questions.size > 1) {
                Text(appText(R.string.question_position, page + 1, prompt.questions.size), style = MaterialTheme.typography.labelMedium)
            }
            key(page) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(question.question, style = MaterialTheme.typography.titleSmall)
                    if (question.detail.isNotBlank()) {
                        ConversationMessageText(question.detail, fromUser = false, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (answer.skipped) {
                        Text(appText(R.string.question_skipped), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Column(
                            modifier = if (question.multiple) Modifier else Modifier.selectableGroup(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            question.options.forEach { option ->
                                ClarificationOption(option, option in answer.selected, question.multiple, enabled) {
                                    if (question.multiple) {
                                        val selected = if (option in answer.selected) answer.selected - option else answer.selected + option
                                        update(answer.copy(selected = selected))
                                    } else {
                                        update(QuestionReply(selected = listOf(option)))
                                    }
                                }
                            }
                        }
                        AppTextField(
                            value = answer.custom,
                            enabled = enabled,
                            onValueChange = { text ->
                                if (text.length <= 1000) {
                                    update(QuestionReply(if (question.multiple) answer.selected else emptyList(), text))
                                }
                            },
                            modifier = Modifier.fillMaxWidth().testTag("clarification-custom"),
                            placeholder = { Text(appText(R.string.question_custom)) },
                            maxLines = 3,
                        )
                    }
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)) {
                if (page > 0) TextButton(onClick = { page-- }, enabled = enabled) { Text(appText(R.string.question_previous)) }
                TextButton(onClick = { update(answer.copy(skipped = !answer.skipped)) }, enabled = enabled) {
                    Text(appText(if (answer.skipped) R.string.question_restore else R.string.question_skip))
                }
                Button(onClick = {
                    if (last) onSubmit(answers.map { if (it.skipped) QuestionReply(skipped = true) else it }) else page++
                },
                    modifier = Modifier.testTag("clarification-next"),
                    shape = AppShapes.control,
                    enabled = enabled && (answer.skipped || answer.selected.isNotEmpty() || answer.custom.isNotBlank())) {
                    Text(appText(if (last) R.string.question_submit else R.string.question_next))
                }
            }
        }
    }
}

@Composable
private fun ClarificationOption(text: String, selected: Boolean, multiple: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = if (multiple) {
        Modifier.toggleable(selected, enabled, Role.Checkbox) { onClick() }
    } else {
        Modifier.selectable(selected, enabled, Role.RadioButton, onClick = onClick)
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AppShapes.control,
        color = if (selected) colors.secondaryContainer else colors.surface,
        contentColor = if (selected) colors.onSecondaryContainer else colors.onSurface,
        border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant),
    ) {
        Row(
            modifier = interaction.heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (multiple) Checkbox(selected, onCheckedChange = null, enabled = enabled)
            else RadioButton(selected, onClick = null, enabled = enabled)
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = LocalContentColor.current.copy(alpha = if (enabled) 1f else 0.38f),
            )
        }
    }
}
