package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.settings.AmbientAudioPreferences
import com.locusable.admh.domain.memory.AudioTags
import com.locusable.admh.speech.*
import com.locusable.admh.speaker.SpeakerMatch
import com.locusable.admh.speaker.SpeakerSpan
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class AudioPipelineTest {
    private suspend fun isolated(block: suspend (Context) -> Unit) {
        val app=ApplicationProvider.getApplicationContext<Context>()
        val root=File(app.cacheDir,"audio-pipeline-${UUID.randomUUID()}").apply { mkdirs() }
        val context=object: ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences("${root.name}-$name",mode)
            override fun getFilesDir()=File(root,"files").apply { mkdirs() }
            override fun getNoBackupFilesDir()=File(root,"private").apply { mkdirs() }
        }
        try { block(context) } finally { root.deleteRecursively() }
    }
    @Test fun textIsSavedBeforeSpeakerWorkAndRetryDoesNotTranscribeAgain() = runBlocking {
        isolated { context ->
            val chunk=AmbientChunk.create(context,"test",1000)
            chunk.append(ShortArray(16000) { 4000 },16000)
            chunk.close()
            var calls=0
            try {
                AmbientChunk.processAligned(context,chunk.id,
                    recognize={
                        calls++
                        TimedTranscript("完整文字。", listOf(TimedText("完整文字。", 0, 16000)), true,
                            audioTags = AudioTags.fromModel("<|HAPPY|>", "<|Laughter|>"))
                    },
                    segment={ SpeechSegment(0,it.size) },
                    enqueueSpeakers={ _,_,_,_,_,rows ->
                        assertEquals("完整文字。",MemoryStore.list(context).single().text)
                        assertEquals(1,rows.size)
                        error("simulate interruption after save")
                    })
                fail("Expected interruption")
            } catch (_: IllegalStateException) { }
            assertTrue(AmbientChunk.processAligned(context,chunk.id,
                recognize={ error("must reuse persisted transcription") },segment={ error("must not segment again") },
                enqueueSpeakers={ _,_,_,_,_,_ -> }))
            assertEquals(1,calls)
            assertEquals(1,MemoryStore.list(context).size)
            assertEquals(AudioTags("happy", "laughter"), MemoryStore.list(context).single().audioTags)
            assertEquals(AudioTags("happy", "laughter"),
                com.locusable.admh.data.memory.MemoryVectors.search(context, "完整文字", embed = { null }).single().audioTags)
            assertFalse(chunk.pcm.exists())
        }
    }
    @Test fun disabledDeletionRetainsOriginalBytesOutsideTranscriptionQueue() = runBlocking {
        isolated { context ->
            AmbientChunk.setDeleteAfterTranscription(context, false)
            val chunk = AmbientChunk.create(context, "test", 1000)
            chunk.append(ShortArray(16000) { 4000 }, 16000)
            chunk.close()
            val original = chunk.pcm.readBytes()
            assertTrue(AmbientChunk.processAligned(context, chunk.id,
                recognize = { TimedTranscript("完整文字。", listOf(TimedText("完整文字。", 0, it.size)), true) },
                segment = { SpeechSegment(0, it.size) },
                enqueueSpeakers = { _, _, _, _, _, _ -> }))
            val retained = File(AppStorage.directory(context, "recordings/retained"), chunk.pcm.name)
            assertArrayEquals(original, retained.readBytes())
            assertTrue(AmbientChunk.pending(context).isEmpty())
            assertEquals("完整文字。", MemoryStore.list(context).single().text)
            AmbientChunk.setDeleteAfterTranscription(context, true)
            assertFalse(retained.exists())
            assertTrue(AmbientAudioPreferences.deleteAfterTranscription(context))
            assertEquals("完整文字。", MemoryStore.list(context).single().text)
        }
    }
    @Test fun enablingDeletionDoesNotWaitForAnInFlightTranscription() = runBlocking {
        isolated { context ->
            AmbientChunk.setDeleteAfterTranscription(context, false)
            val chunk = AmbientChunk.create(context, "retention", 1000)
            chunk.append(ShortArray(16000) { 4000 }, 16000)
            chunk.close()
            val archive = AppStorage.directory(context, "recordings/retained")
            val retained = File(archive, "previous.pcm").apply { writeBytes(byteArrayOf(1, 2)) }
            val started = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val transcription = async {
                AmbientChunk.processAligned(context, chunk.id,
                    recognize = { clip ->
                        started.complete(Unit)
                        resume.await()
                        TimedTranscript("完整文字。", listOf(TimedText("完整文字。", 0, clip.size)), true)
                    },
                    segment = { SpeechSegment(0, it.size) },
                    enqueueSpeakers = { _, _, _, _, _, _ -> })
            }
            val enableDeletion = async {
                started.await()
                AmbientChunk.setDeleteAfterTranscription(context, true)
            }
            try {
                withTimeout(5_000) {
                    enableDeletion.await()
                    assertFalse(retained.exists())
                    assertFalse(transcription.isCompleted)
                }
            } finally {
                resume.complete(Unit)
            }
            assertTrue(transcription.await())
            assertFalse(chunk.pcm.exists())
            assertTrue(archive.listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun transcriptInheritsSpeakerAndScoreFromTheSameTimeline() = runBlocking {
        isolated { context ->
            com.locusable.admh.data.settings.SpeakerRecognitionPreferences.setEnabled(context, true)
            val profile = com.locusable.admh.speaker.SpeakerStore.saveSelf(context, "录入档案", floatArrayOf(1f, 0f))
            val start = System.currentTimeMillis()
            val chunk = AmbientChunk.create(context, "split", start)
            chunk.append(ShortArray(48000) { 4000 }, 48000)
            chunk.close()
            val phrases = listOf("第一位说话。", "重叠发言。", "第二位说话。")
            var calls = 0
            assertTrue(AmbientChunk.processAligned(context, chunk.id,
                recognize = { clip ->
                    assertEquals(48000, clip.size)
                    calls++
                    TimedTranscript(phrases.joinToString(""), phrases.mapIndexed { index, text ->
                        TimedText(text, index * 16000, (index + 1) * 16000)
                    }, true)
                },
                segment = { SpeechSegment(0, it.size) },
                enqueueSpeakers = { _, _, _, _, _, rows -> assertTrue(rows.isEmpty()) },
                analyzeSpeakers = { listOf(
                    SpeakerSpan(0, 16000, SpeakerMatch(profile, "matched", .552f)),
                    SpeakerSpan(16000, 32000, SpeakerMatch(status = "overlap")),
                    SpeakerSpan(32000, 48000, SpeakerMatch(status = "other", score = .331f)),
                ) },
            ))
            assertEquals(1, calls)
            val rows = MemoryStore.list(context).sortedBy { it.startedAt }
            assertEquals(phrases, rows.map { it.text })
            assertEquals(listOf(start, start + 1000, start + 2000), rows.map { it.startedAt })
            assertEquals(listOf("matched", "overlap", "other"), rows.map { it.speaker.status })
            assertEquals(profile, rows[0].speaker.id)
            assertEquals(.552f, rows[0].speaker.score, 0f)
            assertNull(rows[1].speaker.id)
            assertEquals(.331f, rows[2].speaker.score, 0f)
        }
    }

    @Test fun forcedBoundaryCarriesActualAudioAndEndMarkerFlushesIt() = runBlocking {
        isolated { context ->
            val chunk=AmbientChunk.create(context,"test",1000)
            chunk.append(ShortArray(64000) { 4000 },64000)
            chunk.markContinuation(); chunk.close()
            val words=listOf(TimedText("前文。",0,16000),TimedText("尾词",40000,48000))
            assertTrue(AmbientChunk.processAligned(context,chunk.id,
                recognize={ TimedTranscript("前文。尾词",timedSentences(words),true,words) },
                segment={ SpeechSegment(0,it.size) },enqueueSpeakers={ _,_,_,_,_,_ -> }))
            assertEquals("前文。",MemoryStore.list(context).single().text)
            val end=AmbientChunk.create(context,"test",5000); end.close()
            assertTrue(AmbientChunk.processAligned(context,end.id,recognize={ audio ->
                assertEquals(25600,audio.size)
                assertEquals(4000f/32768f,audio.first(),0f)
                TimedTranscript("尾词完成。",listOf(TimedText("尾词完成。",1600,audio.size)),true)
            },segment={ SpeechSegment(0,it.size) },enqueueSpeakers={ _,_,_,_,_,_ -> }))
            assertEquals(setOf("前文。","尾词完成。"),MemoryStore.list(context).map { it.text }.toSet())
        }
    }    @Test fun nearbyShortAudioIsBatchedAndSpeakerResultsArePersisted() = runBlocking {
        isolated { context ->
            com.locusable.admh.data.settings.SpeakerRecognitionPreferences.preferences(context).edit().putLong("enabled-since",0L).commit()
            val profile=com.locusable.admh.speaker.SpeakerStore.saveSelf(context, "测试", floatArrayOf(1f, 0f))
            val first=com.locusable.admh.domain.memory.MemorySegment("job-a","same",1000,1500,"第一句。")
            val second=com.locusable.admh.domain.memory.MemorySegment("job-b","same",1700,2200,"第二句。")
            MemoryStore.saveSegments(context,listOf(first,second))
            for ((key,row) in listOf("1000-a" to first,"1700-b" to second)) {
                com.locusable.admh.speaker.MemorySpeakerJobs.enqueue(context,key,FloatArray(8000) { .2f },row.startedAt,"same",0,listOf(row),schedule=false)
            }
            var calls=0
            com.locusable.admh.speaker.MemorySpeakerJobs.drain(context) { audio ->
                calls++
                assertEquals(19200,audio.size)
                listOf(com.locusable.admh.speaker.SpeakerSpan(0,audio.size,
                    com.locusable.admh.speaker.SpeakerMatch(profile,"matched",.9f)))
            }
            assertEquals(1,calls)
            assertTrue(MemoryStore.list(context).all { it.speaker.id==profile && it.speakerName=="测试" })
        }
    }

    @Test fun failedSpeakerInferenceRetainsAudioAndLaterJobsResumeAfterRetry() = runBlocking {
        isolated { context ->
            com.locusable.admh.data.settings.SpeakerRecognitionPreferences.preferences(context).edit().putLong("enabled-since",0L).commit()
            val profile = com.locusable.admh.speaker.SpeakerStore.saveSelf(context, "测试", floatArrayOf(1f, 0f))
            val rows = listOf(1000L, 10000L, 20000L).mapIndexed { index, start ->
                com.locusable.admh.domain.memory.MemorySegment("retry-$index","same",start,start + 500,"第${index}句。")
            }
            MemoryStore.saveSegments(context, rows)
            rows.forEach { row ->
                com.locusable.admh.speaker.MemorySpeakerJobs.enqueue(context,"${row.startedAt}-${row.id}",
                    FloatArray(8000) { .2f },row.startedAt,"same",0,listOf(row),schedule=false)
            }
            var calls = 0
            try {
                com.locusable.admh.speaker.MemorySpeakerJobs.drain(context) { audio ->
                    if (++calls == 2) throw IllegalStateException("temporary inference failure")
                    listOf(com.locusable.admh.speaker.SpeakerSpan(0,audio.size,
                        com.locusable.admh.speaker.SpeakerMatch(profile,"matched",.9f)))
                }
                fail("Expected inference failure")
            } catch (_: IllegalStateException) { }
            assertEquals(1, MemoryStore.list(context).count { it.speaker.status == "matched" })
            assertTrue(com.locusable.admh.speaker.MemorySpeakerJobs.pendingBytes(context) > 0)
            com.locusable.admh.speaker.MemorySpeakerJobs.drain(context) { audio ->
                listOf(com.locusable.admh.speaker.SpeakerSpan(0,audio.size,
                    com.locusable.admh.speaker.SpeakerMatch(profile,"matched",.9f)))
            }
            assertEquals(3, MemoryStore.list(context).count { it.speaker.id == profile })
            assertEquals(0L, com.locusable.admh.speaker.MemorySpeakerJobs.pendingBytes(context))
        }
    }

    @Test fun togglingSpeakerOffDiscardsQueuedIdentityWithoutRemovingText() = runBlocking {
        isolated { context ->
            com.locusable.admh.data.settings.SpeakerRecognitionPreferences.preferences(context).edit().putLong("enabled-since",0L).commit()
            val row=com.locusable.admh.domain.memory.MemorySegment("job-a","same",1000,1500,"保留原文。")
            MemoryStore.save(context,row)
            com.locusable.admh.speaker.MemorySpeakerJobs.enqueue(context,"1000-a",FloatArray(8000) { .2f },1000,"same",0,listOf(row),schedule=false)
            com.locusable.admh.data.settings.SpeakerRecognitionPreferences.setEnabled(context,false)
            com.locusable.admh.speaker.MemorySpeakerJobs.drain(context) { error("must not identify disabled audio") }
            assertEquals("保留原文。",MemoryStore.list(context).single().text)
            assertEquals("disabled",MemoryStore.list(context).single().speaker.status)
        }
    }
    @Test fun alignedContinuationSurvivesTheNextChunk() = runBlocking {
        isolated { context ->
            val first=AmbientChunk.create(context,"aligned",1000)
            first.append(ShortArray(16000) { 4000 },16000); first.markContinuation(); first.close()
            assertTrue(AmbientChunk.processAligned(context,first.id,
                recognize={ TimedTranscript("前半句",listOf(TimedText("前半句",0,it.size)),true) },
                segment={ SpeechSegment(0,it.size) },enqueueSpeakers={ _,_,_,_,_,_ -> }))
            assertTrue(MemoryStore.list(context).isEmpty())
            val next=AmbientChunk.create(context,"aligned",2000)
            next.append(ShortArray(16000) { 4000 },16000); next.close()
            assertTrue(AmbientChunk.processAligned(context,next.id,
                recognize={ TimedTranscript("前半句继续完成。",listOf(TimedText("前半句继续完成。",0,it.size)),true) },
                segment={ SpeechSegment(0,it.size) },enqueueSpeakers={ _,_,_,_,_,_ -> }))
            assertEquals("前半句继续完成。",MemoryStore.list(context).single().text)
        }
    }
    @Test fun storageRejectsPunctuationButKeepsRealShortSpeech() = runBlocking {
        isolated { context ->
            val rows=listOf(".","。！？","嗯。","啊啊。","123").mapIndexed { i,text ->
                com.locusable.admh.domain.memory.MemorySegment("row-$i","s",1000L+i,2000L+i,text)
            }
            MemoryStore.saveSegments(context,rows)
            assertEquals(setOf("嗯。","啊啊。","123"),MemoryStore.list(context).map { it.text }.toSet())
        }
    }

    @Test fun existingPunctuationOnlyTopicIsMarkedAsHavingNoContent() = runBlocking {
        isolated { context ->
            com.locusable.admh.data.session.SessionStore.locked(context) { db ->
                db.execSQL("INSERT INTO ambient_memory(id,session_id,started_at,ended_at,text) VALUES ('legacy-dot','s',1000,2000,'.')")
                db.execSQL("INSERT INTO memory_topic(id,title,summary,started_at,ended_at,revision) VALUES ('legacy-topic','','',1000,2000,1)")
                db.execSQL("INSERT INTO memory_topic_source(memory_id,topic_id) VALUES ('legacy-dot','legacy-topic')")
            }
            val entry=com.locusable.admh.data.memory.MemoryTopics.timeline(context).single()
            assertFalse(entry.hasContent)
            assertTrue(entry.hiddenByShortFilter)
            assertEquals(".",MemoryStore.list(context).single().text)
        }
    }

}
