package com.locusable.admh

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.speech.SenseVoiceEngine
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.symbols.EmbeddingModelStore
import com.locusable.admh.symbols.EmbeddingNative
import com.locusable.admh.symbols.SymbolMatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NativeAudioPipelineTest {
    private fun wav(file: File): FloatArray {
        val bytes=file.readBytes()
        val buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset=12
        var data: FloatArray?=null
        while(offset+8<=bytes.size) {
            val name=String(bytes,offset,4,Charsets.US_ASCII)
            val length=buffer.getInt(offset+4)
            require(length>=0 && offset+8+length<=bytes.size)
            if(name=="fmt ") {
                assertEquals(1,buffer.getShort(offset+8).toInt())
                assertEquals(1,buffer.getShort(offset+10).toInt())
                assertEquals(16000,buffer.getInt(offset+12))
                assertEquals(16,buffer.getShort(offset+22).toInt())
            }
            if(name=="data") data=FloatArray(length/2) { buffer.getShort(offset+8+it*2)/32768f }
            offset+=8+length+(length%2)
        }
        return checkNotNull(data)
    }
    @Test fun realChineseEnglishAndMixedAudioProduceAlignedText() = runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val zhFile=File(context.cacheDir,"asr-test-zh.wav")
        val enFile=File(context.cacheDir,"asr-test-en.wav")
        assumeTrue(zhFile.isFile && enFile.isFile)
        val model=SpeechModelStore.get(context)
        assumeTrue(model.model.isFile)
        val zh=wav(zhFile); val en=wav(enFile)
        for((name,audio) in listOf("zh" to zh,"en" to en,"mixed" to (zh+FloatArray(8000)+en))) {
            val result=SenseVoiceEngine.transcribeTimed(model,audio)
            android.util.Log.i("AudioValidation","sample=$name aligned=${result.aligned} text=${result.text}")
            assertTrue("$name text missing",result.text.isNotBlank())
            assertTrue("$name timestamp alignment failed",result.aligned)
            if(name!="en") assertTrue(result.text.count { it in '\u4e00'..'\u9fff' }>3)
            if(name!="zh") assertTrue(result.text.count { it in 'a'..'z' || it in 'A'..'Z' }>10)
            assertTrue(result.parts.all { it.start>=0 && it.end<=audio.size && it.end>=it.start })
        }
    }
    @Test fun cachedVectorModelAndExplicitReleasePreserveResults() = runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val store=EmbeddingModelStore.get(context)
        assumeTrue(store.model.isFile && store.tokenizer.isFile)
        SymbolMatcher.exclusive {
            val model=store.model.absolutePath.toByteArray()
            val tokenizer=store.tokenizer.absolutePath.toByteArray()
            val texts=arrayOf("今天讨论了数据库修复".toByteArray())
            EmbeddingNative.release()
            val first=EmbeddingNative.encodeContent(model,tokenizer,texts)
            val second=EmbeddingNative.encodeContent(model,tokenizer,texts)
            assertEquals(384,first.size)
            assertArrayEquals(first,second,0.000001f)
            EmbeddingNative.release()
            val third=EmbeddingNative.encodeContent(model,tokenizer,texts)
            assertArrayEquals(first,third,0.000001f)
        }
    }
}
