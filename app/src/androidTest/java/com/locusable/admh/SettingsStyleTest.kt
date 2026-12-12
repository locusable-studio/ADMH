package com.locusable.admh

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.ui.components.AppShapes
import com.locusable.admh.ui.settings.SettingsGroup
import com.locusable.admh.ui.settings.settingsItemShape
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsStyleTest {
    @get:Rule val compose = createComposeRule()

    @Test fun groupedItemsFillTheRoundedGroupAndStandaloneItemsStayRounded() {
        lateinit var standalone: Shape
        lateinit var grouped: Shape
        compose.setContent {
            MaterialTheme {
                standalone = settingsItemShape()
                SettingsGroup { grouped = settingsItemShape() }
            }
        }
        compose.runOnIdle {
            assertEquals(AppShapes.container, standalone)
            assertEquals(RectangleShape, grouped)
        }
    }
}
