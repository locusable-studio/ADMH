package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.domain.card.ItemLocation
import com.locusable.cuip.speech.*
import com.locusable.cuip.ui.cards.RecordCardContent
import com.locusable.cuip.ui.cards.recordColorNames
import com.locusable.cuip.ui.cards.recordContainerColor
import com.locusable.cuip.ui.cards.recordForegroundColor
import com.locusable.cuip.ui.theme.CuipDarkColors
import com.locusable.cuip.ui.theme.CuipLightColors
import com.locusable.cuip.ui.theme.Typography
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CardAppearanceTest {
    @get:Rule val compose = createComposeRule()
    @Test fun cardsRemainReadableAndActionableInLightAndDarkThemes() {
        var dark by mutableStateOf(false)
        val records = listOf(
            CardRecord("note", File("unused"), "下次旅行，带一本书。", 0, 3000),
            CardRecord("todo", File("unused"), "明天下午三点取快递。", 0, 5000,
                category = "todo", reminderText = "取快递", reminderAt = System.currentTimeMillis() + 86400000),
            CardRecord("item", File("unused"), "钥匙放在玄关抽屉。", 0, 4000,
                category = "item", items = listOf(ItemLocation("钥匙", "玄关抽屉", symbol = "key")))
        )
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) CuipDarkColors else CuipLightColors, typography = Typography) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        records.forEach { record ->
                            for (index in 1..recordColorNames.size) {
                                val base = recordContainerColor(record.category, index)
                                val ink = recordForegroundColor(record.category, index)
                                val inset = ink.copy(alpha = 0.06f).compositeOver(base)
                                for (surface in listOf(base, inset)) {
                                    assertTrue("Color $index contrast", ColorUtils.calculateContrast(ink.toArgb(), surface.toArgb()) >= 4.5)
                                    assertTrue("Color $index secondary contrast", ColorUtils.calculateContrast(ink.copy(alpha = 0.8f).compositeOver(surface).toArgb(), surface.toArgb()) >= 4.5)
                                }
                            }
                            val background = recordContainerColor(record.category)

                            val foreground = recordForegroundColor(record.category)
                            assertTrue(ColorUtils.calculateContrast(foreground.toArgb(), background.toArgb()) >= 4.5)
                            assertTrue(ColorUtils.calculateContrast(foreground.copy(alpha = 0.8f).compositeOver(background).toArgb(), background.toArgb()) >= 4.5)
                            Surface(shape = MaterialTheme.shapes.extraLarge, color = background, contentColor = foreground) {
                                RecordCardContent(record, null, 0, false, {}, {})
                            }
                        }
                    }
                }
            }
        }
        val visual = InstrumentationRegistry.getArguments().getString("visual") == "true"
        compose.onAllNodesWithContentDescription(appText(R.string.archive)).assertCountEquals(3)
        if (visual) Thread.sleep(20000)
        compose.runOnIdle { dark = true }
        compose.onAllNodesWithContentDescription("播放语音").assertCountEquals(3)
        if (visual) Thread.sleep(20000)
    }
}
