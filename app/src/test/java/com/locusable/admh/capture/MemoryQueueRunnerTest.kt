package com.locusable.admh.capture

import com.locusable.admh.application.memory.drainMemoryQueue
import com.locusable.admh.application.memory.nextMemoryStage
import com.locusable.admh.data.memory.MemoryProcessingJob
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
}
