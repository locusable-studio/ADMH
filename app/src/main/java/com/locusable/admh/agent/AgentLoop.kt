package com.locusable.admh.agent

import org.json.JSONArray

internal object AgentLoop {
    fun <Turn, Pending : Any> create(
        journal: SessionJournal<Turn, Pending>,
        next: suspend (JSONArray) -> Turn,
        shouldContinue: suspend (completedSteps: Int) -> Boolean = { true },
        stepLimit: Int = 50,
    ): Agent = ReactLoopAgent(journal, next, shouldContinue, stepLimit)
}
