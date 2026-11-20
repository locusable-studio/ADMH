package com.locusable.admh

import android.graphics.Paint
import android.os.Debug
import androidx.core.content.res.ResourcesCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.ResponsesOutput
import com.locusable.admh.domain.card.MemoryExtractionParser
import com.locusable.admh.symbols.*
import com.locusable.admh.ui.cards.ItemSymbols
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SymbolEmbeddingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun allCatalogSymbolsHaveRealGlyphs() {
        val catalog = ItemSymbols.catalog(context)
        assertEquals(3940, catalog.size)
        val paint = Paint().apply { typeface = ResourcesCompat.getFont(context, R.font.material_symbols_rounded) }
        catalog.forEach { (name, point) -> assertTrue(name, paint.hasGlyph(String(Character.toChars(point)))) }
        assertTrue(catalog.containsKey("eyeglasses"))
        assertTrue(catalog.containsKey("tools_power_drill"))
    }

    @Test fun missingModelUsesDefaultAndIgnoresCloudSymbol() = runBlocking {
val isolated = object : android.content.ContextWrapper(context) {
    override fun getNoBackupFilesDir(): File = File(context.cacheDir, "missing-model-" + java.util.UUID.randomUUID())
}
val store = EmbeddingModelStore(isolated)
assertEquals(EmbeddingModelState.Missing, store.state.value)
        assertEquals(listOf("inventory_2", "inventory_2"), SymbolMatcher.match(context, listOf("眼镜", "钥匙"), store))
        val request = com.locusable.admh.application.intake.IntakeModelRequest.request(AiConfig(model = "test"), org.json.JSONArray(), 0, "Asia/Shanghai")
        assertFalse(request.getString("instructions").contains("symbol"))
        val result = MemoryExtractionParser.parseItems("""{"items":[{"name":"眼镜","location":"桌上","symbol":"eyeglasses"}]}""", "眼镜在桌上")
        assertEquals("inventory_2", result.single().symbol)
    }

    @Test fun nativeMatchesReferenceAndReportsMemory() = runBlocking {
        val directory = File(context.cacheDir, "embedding-test")
        assertTrue(File(directory, "model.onnx").isFile)
        assertTrue(File(directory, "sentencepiece.model").isFile)
        val reference = JSONArray(instrumentation.context.assets.open("symbols/reference.json").bufferedReader().readText())
        val texts = (0 until reference.length()).map { reference.getJSONObject(it).getString("text") }
        fun pss(): Int = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
        val baseline = pss()
        val peak = AtomicInteger(baseline)
        val running = AtomicBoolean(true)
        val sampler = thread {
            while (running.get()) {
                peak.accumulateAndGet(pss(), ::maxOf)
                Thread.sleep(50)
            }
        }
        val started = System.nanoTime()
        val vectors = try {
            EmbeddingNative.encode(File(directory, "model.onnx").absolutePath.toByteArray(),
                File(directory, "sentencepiece.model").absolutePath.toByteArray(),
                texts.map { it.toByteArray() }.toTypedArray())
        } finally { running.set(false); sampler.join() }
        val elapsed = (System.nanoTime() - started) / 1_000_000
        assertEquals(texts.size * 384, vectors.size)
        for (row in texts.indices) {
            val expected = reference.getJSONObject(row).getJSONArray("vector")
            var cosine = 0.0
            for (d in 0 until 384) cosine += expected.getDouble(d) * vectors[row * 384 + d]
            assertTrue("${texts[row]} cosine=$cosine", cosine > 0.99)
        }
        val matches = SymbolMatcher.nearest(context, vectors).map { it.substringAfter(':') }
        val message = "embedding texts=${texts.size} ms=$elapsed baselinePssKiB=$baseline peakPssKiB=${peak.get()} afterPssKiB=${pss()} matches=$matches"
        android.util.Log.i("AdmhEmbeddingTest", message)
        File(directory, "metrics.txt").writeText(message)
        assertEquals("eyeglasses", matches[0])
        assertEquals("key", matches[1])
        assertEquals("battery_charging_full", matches[2])
        assertEquals("eyeglasses", matches[3])
        assertEquals("mobile", matches[4])
        assertTrue(matches[5] in setOf("earbuds", "headphones"))
        assertEquals("passport", matches[6])
        assertEquals("tools_power_drill", matches[7])
        assertEquals("package_2", matches[8])

    }
}
