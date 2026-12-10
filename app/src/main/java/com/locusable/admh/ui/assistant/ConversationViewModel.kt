package com.locusable.admh.ui.assistant

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.locusable.admh.application.conversation.ConversationController
import com.locusable.admh.application.conversation.ChatPreview
import com.locusable.admh.data.CardRepository
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.conversation.ClarificationAnswer
import com.locusable.admh.domain.conversation.userTurnKey
import com.locusable.admh.speech.SpeechModelStore
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal enum class ChatDelivery { SAVING, SAVED, FAILED }

internal data class OutgoingChatMessage(val id: String, val text: String, val generation: Long, val delivery: ChatDelivery = ChatDelivery.SAVING) {
    val key get() = userTurnKey(id)
    val at get() = id.substringBefore('-').toLong()
}

class ConversationViewModel internal constructor(application: Application, context: Context) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, application)

    private val controller = ConversationController(context)
    val models = SpeechModelStore.get(application)
    internal val recordings = CardRepository.changes.map { CardRepository.list(context) }
    internal val homeAssistantContent = controller.homeAssistantContent
    internal val chatPreviews = ChatPreview.observe(context)
    internal val historyClear = controller.historyClear
    private val _outgoingMessages = MutableStateFlow(emptyList<OutgoingChatMessage>())
    internal val outgoingMessages = _outgoingMessages.asStateFlow()

    init {
        viewModelScope.launch {
            historyClear.collect { state ->
                _outgoingMessages.update { messages -> messages.filter { it.generation == state.generation } }
            }
        }
    }

    internal fun sendMessage(text: String, generation: Long): Long? = submitMessage(
        OutgoingChatMessage("${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}", text, generation),
    )

    internal fun retryMessage(id: String): Long? = _outgoingMessages.value
        .firstOrNull { it.id == id && it.delivery == ChatDelivery.FAILED }
        ?.let { submitMessage(it.copy(delivery = ChatDelivery.SAVING)) }

    internal fun acknowledgeMessages(keys: Set<String>) {
        _outgoingMessages.update { messages -> messages.filterNot { it.key in keys && it.delivery != ChatDelivery.SAVING } }
    }

    private fun submitMessage(message: OutgoingChatMessage): Long? {
        val state = historyClear.value
        if (state.inProgress || message.generation != state.generation ||
            _outgoingMessages.value.any { it.generation == state.generation && it.delivery == ChatDelivery.SAVING }) return null
        _outgoingMessages.update { messages -> messages.filterNot { it.id == message.id } + message }
        viewModelScope.launch {
            val delivery = try {
                if (controller.sendText(message.text, message.id, generation = message.generation)) ChatDelivery.SAVED else ChatDelivery.FAILED
            } catch (_: Exception) {
                ensureActive()
                ChatDelivery.FAILED
            }
            _outgoingMessages.update { messages -> messages.map { if (it.id == message.id) it.copy(delivery = delivery) else it } }
        }
        return message.at
    }

    internal suspend fun clearConversation() = controller.clearConversation()

    internal suspend fun loadOlderMessages(session: String, before: Long) = controller.loadOlderMessages(session, before)
    internal suspend fun cancelTask(record: CardRecord) = controller.cancelTask(record)
    internal suspend fun resumeTask(record: CardRecord): ConversationController.ResumeResult = controller.resumeTask(record)
    internal suspend fun sendText(text: String, turnId: String, answer: ClarificationAnswer, generation: Long) =
        controller.sendText(text, turnId, answer, generation)
}
