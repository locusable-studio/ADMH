package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ui.library.ExportPhase
import com.locusable.cuip.ui.library.ExportStatus
import com.locusable.cuip.ui.library.RecordExportAction
import com.locusable.cuip.ui.library.RecordExportRow
import com.locusable.cuip.ui.settings.SettingsGroup
import com.locusable.cuip.ui.settings.SettingsRow
import com.locusable.cuip.ui.theme.CuipTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RecordExportUiTest {
    @get:Rule val compose = createComposeRule()
    @Test fun exportProgressMatchesSettingsAndAllStagesRemainActionable() {
        var status by mutableStateOf(ExportStatus(ExportPhase.PACKING, 128, 560))
        var cancelled = false
        compose.setContent { CuipTheme {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                SettingsGroup {
                    RecordExportRow(RecordExportAction(status, {}, { cancelled = true }))
                    SettingsRow("归档记录", icon = R.drawable.ic_archive) {}
                }
            }
        } }
        compose.onNodeWithText("正在打包 128 / 560 条").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle { assertTrue(cancelled) }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.cacheDir, "export-progress.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.runOnIdle { status = ExportStatus(ExportPhase.SAVING) }
        compose.onNodeWithText("正在保存文件…").assertIsDisplayed()
        compose.runOnIdle { status = ExportStatus(ExportPhase.CANCELLING) }
        compose.onNodeWithText("取消").assertIsNotEnabled()
        compose.runOnIdle { status = ExportStatus(message = "已导出 560 条记录") }
        compose.onNodeWithText("已导出 560 条记录").assertIsDisplayed()
        compose.onNodeWithText("导出全部记录").assertHasClickAction()
    }
}
