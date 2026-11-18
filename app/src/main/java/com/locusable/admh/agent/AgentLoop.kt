package com.locusable.admh.agent

import org.json.JSONArray
import org.json.JSONObject

internal object AgentLoop {
    fun create(
        journal: SessionJournal,
        next: suspend (JSONArray) -> JSONObject,
        shouldContinue: suspend (completedSteps: Int) -> Boolean = { true },
    ): Agent = ReactLoopAgent(journal, next, shouldContinue)
}
