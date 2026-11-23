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
            val id=SpeakerStore.saveSelf(context, "Me", vector)
            val result=SpeakerEngine.identify(context,samples.copyOfRange(middle,end))
            assertTrue("Held-out speech should match enrolled voice: $result",result.any{it.match.id==id})
            val other=turns.first{it.speaker!=longTurn.speaker && it.end-it.start>3}
            val unknown=SpeakerEngine.identify(context,samples.copyOfRange((other.start*16000).toInt(),(other.end*16000).toInt().coerceAtMost(samples.size)))
            assertFalse("Another voice must not match the known person",unknown.any{it.match.id==id})
            assertTrue(unknown.any{it.match.status=="other"})
            val otherStart = (other.start * 16_000).toInt()
            val otherEnd = (other.end * 16_000).toInt().coerceAtMost(samples.size)
            compareShortSpeech("CAM++", config, samples, start, middle, end, otherStart, otherEnd)
            val alternative = File(app.cacheDir, "eres2netv2.onnx")
            if (alternative.isFile) {
                compareShortSpeech("ERes2NetV2", config.copy(model = alternative.absolutePath),
                    samples, start, middle, end, otherStart, otherEnd)
            }
            fun repeatVoice(start:Int,end:Int):FloatArray {
                val voice=samples.copyOfRange(start,end)
                return FloatArray(20*16000){voice[it%voice.size]}
            }
            val first = SpeakerEngine.enroll(context, repeatVoice(start, middle))
            val second = SpeakerEngine.enroll(context, repeatVoice(middle, end))
            val third = SpeakerEngine.enroll(context, repeatVoice(start, end))
            val enrolled = checkNotNull(consistentEnrollment(listOf(first, second, third)))
            assertTrue(SpeakerMath.cosine(vector,enrolled)>=ENROLLMENT_MIN_SIMILARITY)
            val differentSpeaker = SpeakerEngine.enroll(context, repeatVoice(otherStart, otherEnd))
            assertNull("Enrollment must reject different speakers", consistentEnrollment(listOf(first, second, differentSpeaker)))
            val mixed=SpeakerEngine.identify(context,samples.copyOf(30*16000))
            assertTrue(mixed.size>1)
            assertTrue(mixed.any{it.match.status=="other" || it.match.status=="unidentified"})
        } finally { root.deleteRecursively() }
    }

    private fun compareShortSpeech(
        model: String, config: SpeakerEmbeddingExtractorConfig, samples: FloatArray,
        start: Int, middle: Int, end: Int, otherStart: Int, otherEnd: Int,
    ) {
        val extractor = SpeakerEmbeddingExtractor(config = config)
        try {
            fun embed(from: Int, until: Int): FloatArray {
                val stream = extractor.createStream()
                return try {
                    stream.acceptWaveform(samples.copyOfRange(from, until), 16_000)
                    stream.inputFinished()
                    assertTrue(extractor.isReady(stream))
                    extractor.compute(stream)
                } finally {
                    stream.release()
                }
            }
            val reference = embed(start, middle)
            val enrollment = (0 until 3).map { part ->
                embed(start + (middle - start) * part / 3, start + (middle - start) * (part + 1) / 3)
            }
            val combined = checkNotNull(meanSpeakerEmbedding(enrollment))
            for (size in listOf(8_000, 16_000, 32_000, 48_000)) {
                fun probes(from: Int, until: Int) = (from..(until - size) step size).map { embed(it, it + size) }
                val started = android.os.SystemClock.elapsedRealtime()
                val target = probes(middle, end)
                val impostor = probes(otherStart, otherEnd)
                val elapsed = android.os.SystemClock.elapsedRealtime() - started
                for ((label, enrolled) in listOf("single" to reference, "combined" to combined)) {
                    val targetScores = target.map { SpeakerMath.cosine(it, enrolled) }
                    val impostorScores = impostor.map { SpeakerMath.cosine(it, enrolled) }
                    val rejected = targetScores.count { it <= SpeakerMath.MATCH }
                    val accepted = impostorScores.count { it > SpeakerMath.MATCH }
                    android.util.Log.i("SpeakerFixture",
                        "$model ${size / 16}ms $label misses=$rejected/${target.size} " +
                            "falseAccepts=$accepted/${impostor.size} elapsedMs=$elapsed " +
                            "targetScores=$targetScores impostorScores=$impostorScores")
                }
            }
        } finally {
            extractor.release()
        }
    }
}
