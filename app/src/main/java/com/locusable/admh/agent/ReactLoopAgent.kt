package com.locusable.admh.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray

internal class ReactLoopAgent<Turn, Pending : Any>(
    private val journal: SessionJournal<Turn, Pending>,
    private val next: suspend (JSONArray) -> Turn,
    private val shouldContinue: suspend (completedSteps: Int) -> Boolean,
    private val stepLimit: Int,
) : Agent {
    override suspend fun run(): RunState {
        var completedSteps = 0
        try {
            while (shouldContinue(completedSteps)) {
                if (completedSteps >= stepLimit) throw AgentTurnLimitException(stepLimit)
                currentCoroutineContext().ensureActive()
                val call = journal.pending() ?: when (val step = journal.accept(next(journal.context()))) {
                    is AcceptedStep.Execute -> step.call
                    is AcceptedStep.Ended -> return step.state
                }
                currentCoroutineContext().ensureActive()
                val state = journal.execute(call)
                if (state != RunState.RUNNING) return state
                completedSteps++
            }
            journal.pause("本次处理已暂停，已完成的修改已保存。可以继续，也可以补充或取消任务。")
            return RunState.PAUSED
        } catch (error: CancellationException) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                try { journal.pause("处理已中断，已完成的操作和待执行步骤已保留。") }
                catch (checkpointError: Exception) { error.addSuppressed(checkpointError) }
            }
            throw error
        }
    }
}
