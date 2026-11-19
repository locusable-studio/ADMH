package com.locusable.admh

import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryVectors

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.capture.*
import com.locusable.admh.speaker.*
import com.locusable.admh.speech.SpeechSegment
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class SpeakerMemoryTest {
    private suspend fun isolated(block:suspend(Context)->Unit) {
        val base=ApplicationProvider.getApplicationContext<Context>()
        val root=File(base.cacheDir,"speaker-test-${UUID.randomUUID()}").apply{mkdirs()}
        val context=object:ContextWrapper(base){override fun getFilesDir()=root;override fun getNoBackupFilesDir()=root}
val preferences = com.locusable.admh.data.settings.SpeakerRecognitionPreferences.preferences(context)
val key = com.locusable.admh.data.settings.SpeakerRecognitionPreferences.KEY
val original = preferences.getLong(key, -1L)
preferences.edit().putLong(key, 0L).commit()
try { block(context) } finally {
    preferences.edit().putLong(key, original).commit()
    root.deleteRecursively()
}
    }
    @Test fun selfEnrollmentReusesFixedProfileAndIgnoresLegacyProfiles() = runBlocking {
        isolated { context ->
            val other = SpeakerStore.save(context, null, "Other", floatArrayOf(0f, 1f), false)
            val legacySelf = SpeakerStore.save(context, null, "Legacy self", floatArrayOf(1f, 0f), true)
            assertNull(SpeakerStore.currentSelf(context))
            val first = SpeakerStore.saveSelf(context, "Me", floatArrayOf(1f, 0f))
            assertEquals(SpeakerStore.SELF_ID, first)
            assertEquals(first, SpeakerStore.saveSelf(context, "Me", floatArrayOf(1f, 1f)))
            assertArrayEquals(floatArrayOf(1f, 1f), SpeakerStore.currentSelf(context)?.embedding, 0f)
            assertEquals(1, SpeakerStore.list(context).count { it.id == first })
            SpeakerStore.deleteSelf(context)
            assertNull(SpeakerStore.currentSelf(context))
            assertEquals(setOf(other, legacySelf), SpeakerStore.list(context).map { it.id }.toSet())
        }
    }
    @Test fun renameSelfFilterAndDeletePreserveText()=runBlocking {
        isolated { context ->
            val a=SpeakerStore.save(context,null,"Alice",floatArrayOf(1f,0f),true)
            val b=SpeakerStore.save(context,null,"Bob",floatArrayOf(0f,1f),false)
            MemoryStore.save(context,MemorySegment("a","s",1,2,"project budget",SpeakerMatch(a,"matched",.9f)))
            MemoryStore.save(context,MemorySegment("b","s",3,4,"project budget",SpeakerMatch(b,"matched",.9f)))
            assertEquals(listOf("a"),MemoryVectors.search(context,"budget",speaker="self",embed={null}).map{it.id})
            assertEquals(listOf("b"),MemoryVectors.search(context,"",speaker="Bob",embed={null}).map{it.id})
            SpeakerStore.save(context,b,"Bob",null,true)
            assertEquals(setOf("a", "b"), MemoryVectors.search(context,"budget",speaker="self",embed={null}).map{it.id}.toSet())
            SpeakerStore.save(context,a,"Alice renamed",null,false)
            assertEquals("Alice renamed",MemoryStore.list(context).first{it.id=="a"}.speakerName)
            assertEquals(listOf("b"),MemoryVectors.search(context,"budget",speaker="self",embed={null}).map{it.id})
            SpeakerStore.delete(context,a)
            val row=MemoryStore.list(context).first{it.id=="a"}
            assertEquals("project budget",row.text)
            assertEquals("unidentified",row.speaker.status)
            assertNull(row.speaker.id)
            val batch=checkNotNull(MemoryStore.nextBatch(context,100))
            assertTrue(batch.input.contains("Bob"))
        }
    }
    @Test fun alignedChunksRetainTextAndReceiveSpeakerResultsIndependently() = runBlocking {
        isolated { context ->
            com.locusable.admh.data.settings.SpeakerRecognitionPreferences.preferences(context)
                .edit().putLong("enabled-since", 0L).commit()
            val a = SpeakerStore.save(context, null, "A", floatArrayOf(1f,0f), false)
            val b = SpeakerStore.save(context, null, "B", floatArrayOf(0f,1f), false)
            for ((index, profile) in listOf(a,b).withIndex()) {
                val text = "第${index+1}人的句子。"
                val chunk = AmbientChunk.create(context, "s", 1000L + index * 2000)
                chunk.append(ShortArray(16000) { 4000 }, 16000)
                chunk.close()
                assertTrue(AmbientChunk.processAligned(context, chunk.id,
                    recognize = { com.locusable.admh.speech.TimedTranscript(text,
                        listOf(com.locusable.admh.speech.TimedText(text,0,it.size)),true) },
                    segment = { SpeechSegment(0,it.size) },
                    enqueueSpeakers = { key,audio,start,session,enabled,rows ->
                        com.locusable.admh.speaker.MemorySpeakerJobs.enqueue(context,key,audio,start,session,enabled,rows,schedule=false)
                    }))
                com.locusable.admh.speaker.MemorySpeakerJobs.drain(context) {
                    listOf(SpeakerSpan(0,it.size,SpeakerMatch(profile,"matched",.9f)))
                }
                assertTrue(AmbientChunk.processAligned(context, chunk.id, recognize = { error("Must not repeat") }))
            }
            val rows = MemoryStore.list(context)
            assertEquals(2, rows.size)
            assertEquals(setOf(a,b), rows.map { it.speaker.id }.toSet())
        }
    }
    @Test fun unavailableProfilesPauseWithoutDroppingAudioAndResumeAfterEnrollment() = runBlocking {
        isolated { context ->
            val row = MemorySegment("waiting", "session", 1000, 2000, "保留的文字")
            MemoryStore.save(context, row)
            MemorySpeakerJobs.enqueue(context,"waiting",FloatArray(16000),1000,"session",0,listOf(row),schedule=false)
            var attempts = 0
            MemorySpeakerJobs.drain(context) { attempts++; throw SpeakerProfilesUnavailable() }
            assertEquals(SpeakerQueueState.REGISTRATION_REQUIRED, MemorySpeakerJobs.state.value)
            assertTrue(MemorySpeakerJobs.pendingBytes(context) > 0)
            MemorySpeakerJobs.drain(context) { attempts++; error("Must stay paused") }
            assertEquals(1, attempts)
            val id = SpeakerStore.save(context,null,"重新录入",floatArrayOf(1f,0f),true)
            MemorySpeakerJobs.drain(context) { listOf(SpeakerSpan(0,it.size,SpeakerMatch(id,"matched",.9f))) }
            assertEquals(0L,MemorySpeakerJobs.pendingBytes(context))
            assertEquals(id,MemoryStore.list(context).single().speaker.id)
            assertEquals(SpeakerQueueState.IDLE,MemorySpeakerJobs.state.value)
        }
    }
    @Test fun encryptedVoiceprintsAreBoundToTheirProfile()
 {
        val vector=floatArrayOf(.1f,.9f)
        val encrypted=SpeakerCipher.encrypt("one",vector)
        assertFalse(encrypted.contains("["))
        assertArrayEquals(vector,SpeakerCipher.decrypt("one",encrypted),0f)
        assertEquals(0,SpeakerCipher.decrypt("two",encrypted).size)
        assertEquals(0,SpeakerCipher.decrypt("one","corrupt").size)
    }
    @Test fun sharedEnrollmentConsumesAudioAndReleasesWithoutSavingIt() {
        val session=SpeakerEnrollment.begin()
        try {
            session.startPart()
            assertTrue(SpeakerEnrollment.route(ShortArray(1600){100},1600))
            assertEquals(1600,session.stopPart().size)
            assertTrue(SpeakerEnrollment.route(ShortArray(1600){100},1600))
            assertEquals(0,session.snapshot().size)
        } finally{session.close()}
        assertFalse(SpeakerEnrollment.route(ShortArray(1600),1600))
    }
}
