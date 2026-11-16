package com.locusable.admh.domain.authorization

import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object ConfirmationSession {
    private val token = MutableStateFlow(UUID.randomUUID().toString())
    val revisions = token.asStateFlow()
    val current: String get() = token.value
    fun end() { token.value = UUID.randomUUID().toString() }
}
