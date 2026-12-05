package com.locusable.admh.ui.assistant

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import com.locusable.admh.application.conversation.ConversationController
import com.locusable.admh.application.conversation.ChatPreview
import com.locusable.admh.data.CardRepository
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.conversation.ClarificationAnswer
import com.locusable.admh.speech.SpeechModelStore
import kotlinx.coroutines.flow.map

class ConversationViewModel internal constructor(application: Application, context: Context) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, application)

    private val recordsContext = context
    private val controller = ConversationController(context)
    val models = SpeechModelStore.get(application)
    internal val recordings = CardRepository.changes.map { CardRepository.list(context) }
    internal val homeAssistantContent = controller.homeAssistantContent
    internal val chatPreviews = ChatPreview.observe(context)
    internal suspend fun loadOlderMessages(session: String, before: Long) = controller.loadOlderMessages(session, before)
    internal suspend fun cancelTask(record: CardRecord) = controller.cancelTask(record)
    internal suspend fun resumeTask(record: CardRecord): ConversationController.ResumeResult = controller.resumeTask(record)
    internal suspend fun compactSession() = controller.compactSession()
    internal suspend fun sendText(text: String, turnId: String = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}",
        answer: ClarificationAnswer? = null,
    ) = controller.sendText(text, turnId, answer)
}
