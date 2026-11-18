package com.locusable.admh.capture

import com.locusable.admh.application.memory.drainMemoryQueue
import com.locusable.admh.application.memory.nextMemoryStage
import com.locusable.admh.data.memory.MemoryProcessingJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MemoryQueueRunnerTest {
    private class Queue {
        val jobs = mutableListOf(MemoryProcessingJob(1,1000,"partition"),MemoryProcessingJob(2,2000,"partition"))
        fun head() = jobs.firstOrNull { it.stage != "done" }
        fun advance(job: MemoryProcessingJob) {
            val index = jobs.indexOf(job)
            check(index >= 0)
            jobs[index] = job.copy(stage=nextMemoryStage(job.stage))
        }
    }
    @Test fun processesEveryStageBeforeStartingNextBatch() = runBlocking {
        val queue = Queue()
        val order = mutableListOf<String>()
        assertTrue(drainMemoryQueue({queue.head()},{queue.advance(it)},{order += "${it.id}:${it.stage}"; true}))
        assertEquals(listOf("1:partition","1:titles","1:cards","1:daily","2:partition","2:titles","2:cards","2:daily"),order)
    }
    @Test fun failedTitleBlocksExtractionAndNextBatchAndResumesAfterRestart() = runBlocking {
        val queue = Queue()
        val firstRun = mutableListOf<String>()
        try {
            drainMemoryQueue({queue.head()},{queue.advance(it)},{
                firstRun += "${it.id}:${it.stage}"
                if (it.stage == "titles") error("network failure")
                true
            })
            fail("Must propagate failure")
        } catch(_: IllegalStateException) { }
        assertEquals(listOf("1:partition","1:titles"),firstRun)
        assertEquals("titles",queue.head()?.stage)
        val secondRun = mutableListOf<String>()
        assertTrue(drainMemoryQueue({queue.head()},{queue.advance(it)},{secondRun += "${it.id}:${it.stage}"; true}))
        assertEquals("1:titles",secondRun.first())
        assertFalse(secondRun.contains("1:partition"))
    }
    @Test fun incompleteSubBatchesKeepTheirStageAndYieldWithoutSkipping() = runBlocking {
        val queue = Queue()
        var calls = 0
        assertFalse(drainMemoryQueue({queue.head()},{queue.advance(it)},{calls++; false},maxBatches=3))
        assertEquals(3,calls)
        assertEquals("partition",queue.head()?.stage)
        assertEquals(1L,queue.head()?.id)
    }
    @Test fun cancellationLeavesTheCurrentStepPending() = runBlocking {
        val queue = Queue()
        try {
            drainMemoryQueue({queue.head()},{queue.advance(it)},{throw CancellationException()})
            fail("Must propagate cancellation")
        } catch(_: CancellationException) { }
        assertEquals("partition",queue.head()?.stage)
    }
}
