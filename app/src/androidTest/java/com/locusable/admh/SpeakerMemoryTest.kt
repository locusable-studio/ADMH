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
        val context=object:ContextWrapper(base){override fun getFilesDir()=root;override fun getNoBackupFilesDir()=root;override fun getApplicationContext()=this}
val preferences = com.locusable.admh.data.settings.SpeakerRecognitionPreferences.preferences(context)
val key = com.locusable.admh.data.settings.SpeakerRecognitionPreferences.KEY
val original = preferences.getLong(key, -1L)
preferences.edit().putLong(key, 0L).commit()
try { block(context) } finally {
    preferences.edit().putLong(key, original).commit()
    root.deleteRecursively()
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
            SpeakerStore.save(context,a,"Alice renamed",null,false)
            SpeakerStore.save(context,b,"Bob",null,true)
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
    @Test fun crossChunkTextNeverJoinsDifferentSpeakersAndRetryIsIdempotent()=runBlocking {
        isolated {context ->
            val a=SpeakerStore.save(context,null,"A",floatArrayOf(1f,0f),false)
            val b=SpeakerStore.save(context,null,"B",floatArrayOf(0f,1f),false)
            suspend fun chunk(time:Long, text:String, speaker:String, continuation:Boolean):String {
                val chunk=AmbientChunk.create(context,"s",time)
                chunk.append(ShortArray(4000){1000},4000)
                if(continuation)chunk.markContinuation()
                chunk.close()
                assertTrue(AmbientChunk.process(context,chunk.id,{text},{SpeechSegment(0,it.size)}, {listOf(SpeakerSpan(0,it.size,SpeakerMatch(speaker,"matched",.9f)))}))
                return chunk.id
            }
            chunk(1000,"第一人的句子。",a,true)
            val last=chunk(2000,"第二人的句子。",b,false)
            val rows=MemoryStore.list(context)
            assertEquals(2,rows.size)
            assertEquals(setOf(a,b),rows.map{it.speaker.id}.toSet())
            assertFalse(rows.any{it.text.contains("第一人") && it.text.contains("第二人")})
            assertTrue(AmbientChunk.process(context,last,{error("must not run")}))
            assertEquals(rows,MemoryStore.list(context))
        }
    }
    @Test fun silentTranscriptionOfAnotherSpeakerStillBreaksContinuation()=runBlocking {
        isolated { context ->
            val a=SpeakerStore.save(context,null,"A",floatArrayOf(1f,0f),false)
            val b=SpeakerStore.save(context,null,"B",floatArrayOf(0f,1f),false)
            fun newChunk(time:Long,continuation:Boolean):AmbientChunk {
                val chunk=AmbientChunk.create(context,"session",time)
                chunk.append(ShortArray(8000){1000},8000)
                if(continuation)chunk.markContinuation()
                chunk.close()
                return chunk
            }
            val first=newChunk(1000,true)
            AmbientChunk.process(context,first.id,{"原先的话。"},{SpeechSegment(0,it.size)}, {listOf(SpeakerSpan(0,it.size,SpeakerMatch(a,"matched")))})
            val second=newChunk(2000,false)
            var calls=0
            AmbientChunk.process(context,second.id,{if(calls++==0) "" else "后来的一句。"},{SpeechSegment(0,it.size)}, {
                listOf(SpeakerSpan(0,4000,SpeakerMatch(b,"matched")),SpeakerSpan(4000,8000,SpeakerMatch(a,"matched")))
            })
            val rows=MemoryStore.list(context)
            assertEquals(2,rows.size)
            assertFalse(rows.any{it.text.contains("原先") && it.text.contains("后来")})
        }
    }
    @Test fun encryptedVoiceprintsAreBoundToTheirProfile() {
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
