package com.locusable.admh

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class AppLanguageTest {
    @Test fun englishGenerationOverridesSourceAndPreviousDraftLanguage() {
        val instructions = AppLanguage.generationInstructions(Locale.ENGLISH)
        assertTrue(instructions.contains("Output language: en"))
        assertTrue(instructions.contains("当前 App 语言优先于来源资料、旧稿"))
        assertTrue(instructions.contains("early morning, morning, noon, afternoon and evening"))
        assertTrue(instructions.contains("保留逐字引用"))
    }

    @Test fun generationLanguageMatchesTheSupportedAppLanguages() {
        assertTrue(AppLanguage.generationInstructions(Locale.SIMPLIFIED_CHINESE).contains("Output language: zh"))
        assertTrue(AppLanguage.generationInstructions(Locale.US).contains("Output language: en"))
        assertTrue(AppLanguage.generationInstructions(Locale.FRENCH).contains("Output language: en"))
    }
}
