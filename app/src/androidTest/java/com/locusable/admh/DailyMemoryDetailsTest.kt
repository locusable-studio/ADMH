package com.locusable.admh

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.locusable.admh.ui.memory.DailyMemoryDetail
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test

class DailyMemoryDetailsTest {
    @get:Rule val compose = createComposeRule()

@Test fun summaryAndTopicUseSameClickableCardWithOptionalTime() {
    var opened = false
    compose.setContent { MaterialTheme {
        androidx.compose.foundation.layout.Column {
            com.locusable.admh.ui.memory.MemorySummaryCard("全天总结标题", "全天总结摘要", { opened = true },
                overline = appText(R.string.memory_daily_summary),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer)
            com.locusable.admh.ui.memory.MemorySummaryCard("主题标题", "主题摘要", {},
                overline = "10:00–11:00")
        }
    } }
    compose.onNodeWithText("10:00–11:00", substring = true).assertIsDisplayed()
    compose.onNodeWithText("全天总结摘要", substring = true).performClick()
    compose.runOnIdle { org.junit.Assert.assertTrue(opened) }
    compose.onAllNodes(isDialog()).assertCountEquals(0)
}

    @Test fun dailySummaryUsesPageAndBothBackActions() {
        var open by mutableStateOf(true)
        val result = JSONObject().put("title", "全天总结标题").put("body", "全天总结正文")
            .put("highlights", org.json.JSONArray())
        compose.setContent { MaterialTheme {
            if (open) DailyMemoryDetail(com.locusable.admh.domain.memory.DailySummaryContent.decode(result.toString()), com.locusable.admh.domain.memory.MemoryDay(java.time.LocalDate.of(2026, 11, 16), java.time.ZoneId.systemDefault())) { open = false }
        } }
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        compose.onNodeWithText("全天总结标题").assertIsDisplayed()
        compose.onNodeWithText("全天总结正文").assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.back)).performClick()
        compose.runOnIdle { org.junit.Assert.assertFalse(open); open = true }
        compose.onNodeWithText("全天总结标题").assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        compose.runOnIdle { org.junit.Assert.assertFalse(open) }
    }
}
