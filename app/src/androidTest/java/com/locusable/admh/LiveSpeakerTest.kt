package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.k2fsa.sherpa.onnx.*
import com.locusable.admh.speaker.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class LiveSpeakerTest {
    @Test fun actualModelsDownloadSegmentAndMatchHeldOutSpeech()=runBlocking {
        val app=ApplicationProvider.getApplicationContext<Context>()
        val fixture=File(app.cacheDir,"speaker-fixture.wav")
        assumeTrue("Stage the official four-speaker fixture before this opt-in test",fixture.isFile)
        val models=SpeakerModelStore.get(app)
        if(models.state.value!=SpeakerModelState.Ready) {
            models.download()
            withTimeout(180_000) { models.state.first{it==SpeakerModelState.Ready || it is SpeakerModelState.Failed} }
        }
        assertEquals(SpeakerModelState.Ready,models.state.value)
        val samples=WaveReader.readWave(fixture.absolutePath).also{assertEquals(16000,it.sampleRate)}.samples
        val config=SpeakerEmbeddingExtractorConfig(model=models.model.absolutePath,numThreads=1)
        val diarizer=OfflineSpeakerDiarization(config=OfflineSpeakerDiarizationConfig(
            segmentation=OfflineSpeakerSegmentationModelConfig(pyannote=OfflineSpeakerSegmentationPyannoteModelConfig(model=models.segmentation.absolutePath),numThreads=1),
            embedding=config,clustering=FastClusteringConfig(numClusters=-1,threshold=.5f)))
        val turns=try{diarizer.process(samples)}finally{diarizer.release()}
        assertTrue("Must detect distinct voices",turns.map{it.speaker}.distinct().size>=2)
        val longTurn=turns.filter{it.end-it.start>6}.maxBy{it.end-it.start}
        val start=(longTurn.start*16000).toInt()
        val end=(longTurn.end*16000).toInt().coerceAtMost(samples.size)
        val middle=(start+end)/2
        val extractor=SpeakerEmbeddingExtractor(config=config)
        val stream=extractor.createStream()
        val vector=try{stream.acceptWaveform(samples.copyOfRange(start,middle),16000);stream.inputFinished();assertTrue(extractor.isReady(stream));extractor.compute(stream)}finally{stream.release();extractor.release()}
        val root=File(app.cacheDir,"live-speaker-${UUID.randomUUID()}").apply{mkdirs()}
        val context=object:ContextWrapper(app){override fun getFilesDir()=root;override fun getNoBackupFilesDir()=root}
        try {
            val id=SpeakerStore.save(context,null,"Fixture speaker",vector,false)
            val result=SpeakerEngine.identify(context,samples.copyOfRange(middle,end))
            assertTrue("Held-out speech should match enrolled voice: $result",result.any{it.match.id==id})
            val other=turns.first{it.speaker!=longTurn.speaker && it.end-it.start>3}
            val unknown=SpeakerEngine.identify(context,samples.copyOfRange((other.start*16000).toInt(),(other.end*16000).toInt().coerceAtMost(samples.size)))
            assertFalse("Another voice must not match the known person",unknown.any{it.match.id==id})
            assertTrue(unknown.any{it.match.status=="other"})
            fun repeatVoice(start:Int,end:Int):FloatArray {
                val voice=samples.copyOfRange(start,end)
                return FloatArray(20*16000){voice[it%voice.size]}
            }
            val enrolled=SpeakerEngine.enroll(context,repeatVoice(start,middle) + repeatVoice(middle,end))
            assertTrue(SpeakerMath.cosine(vector,enrolled)>=ENROLLMENT_MIN_SIMILARITY)
            var rejected=false
            try { SpeakerEngine.enroll(context,repeatVoice(start,middle) + repeatVoice((other.start*16000).toInt(),(other.end*16000).toInt().coerceAtMost(samples.size))) }
            catch(_:IllegalStateException){rejected=true}
            assertTrue("Enrollment must reject different speakers",rejected)
            val mixed=SpeakerEngine.identify(context,samples.copyOf(30*16000))
            assertTrue(mixed.size>1)
            assertTrue(mixed.any{it.match.status=="other" || it.match.status=="unidentified"})
        } finally { root.deleteRecursively() }
    }
}
