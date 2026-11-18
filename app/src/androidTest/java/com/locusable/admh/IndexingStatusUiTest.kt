package com.locusable.admh

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.locusable.admh.data.index.IndexingProgress
import com.locusable.admh.ui.settings.IndexingBannerContent
import org.junit.Rule
import org.junit.Test

class IndexingStatusUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun missingModelExplainsWhyCurrentIndexingIsWaiting() {
        val progress = mutableStateOf(IndexingProgress("waiting_model", 2, 3))
        compose.setContent {
            MaterialTheme { IndexingBannerContent(progress.value, {}, {}) }
        }
        compose.onNodeWithText(appText(R.string.indexing_waiting)).assertIsDisplayed()
    }
}
