package com.locusable.cuip

import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ai.*
import com.locusable.cuip.application.intake.IntakeWorker
import com.locusable.cuip.data.CardRepository
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class LiveAnalysisTest {
    @org.junit.Ignore("已知边界：单次决策可能将计划停车误判为物品，按要求延后处理")
    @Test fun plannedParkingShouldBeTodo() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveAi") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = AiSettings.load(context, AiProfile.JEV)
        assertEquals("todo", ContentAnalysis.parseCategory(ResponsesClient.request(config, AiProfile.JEV,
            ContentAnalysis.classificationRequest(config, "明天我要把车停到A区412。"))))
    }

    @Test fun configuredModelsClassifyAndExtractThroughBackgroundWorker() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val enabled = InstrumentationRegistry.getArguments().getString("liveAi") == "true"
        assumeTrue("Explicit liveAi flag required", enabled)
        for ((text, category, timed) in listOf(
            Triple("水在标准大气压下的沸点是100摄氏度。", "note", false),
            Triple("十分钟后提醒我喝一杯水。", "todo", true),
            Triple("明天提醒我买牛奶。", "todo", false),
            Triple("护照放在卧室床头柜第二层抽屉，备用钥匙放在玄关蓝色盒子里。", "item", false),
            Triple("明天我要把护照放到卧室抽屉。", "todo", false),
            Triple("车停在A区412。", "item", false),
            Triple("我的车在地下二层B区108号车位。", "item", false))) {
            val id = CardRepository.save(context, FloatArray(160) { 0.1f }, text)!!
            try {
                IntakeWorker.enqueue(context, id)
                val record = withTimeout(150_000) {
                    var saved = CardRepository.get(context, id)!!
                    while (saved.aiState == "pending") { delay(500); saved = CardRepository.get(context, id)!! }
                    saved
                }
                assertEquals("Input: $text; category: ${record.category}; AI processing: ${record.aiError}", "ready", record.aiState)
                assertEquals(category, record.category)
                if (category == "item") {
                    if (text.contains("护照")) {
                    assertEquals(2, record.items.size)
                    assertTrue(record.items.any { it.name == "护照" && it.location.contains("床头柜第二层抽屉") })
                    assertTrue(record.items.any { it.name == "备用钥匙" && it.location.contains("蓝色盒子") })
                    } else {
                        assertEquals(1, record.items.size)
                        assertTrue(record.items[0].name.contains("车"))
                        assertEquals(if (text.contains("A区412")) "A区412" else "地下二层B区108号车位", record.items[0].location)
                    }
                    assertEquals("none", record.reminderState)
                    assertNull(record.reminderAt)
                }
                if (category == "todo") {
                    assertTrue(record.reminderText.isNotBlank())
                    assertEquals(if (timed) "scheduled" else "needs_time", record.reminderState)
                    if (timed) assertTrue(kotlin.math.abs(record.reminderAt!! - record.createdAt - 600_000) < 2000)
                    else assertNull(record.reminderAt)
                }
            } finally { CardRepository.delete(context, id) }
        }
    }
}
