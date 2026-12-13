package com.locusable.admh

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.prompts.AppPrompts
import com.locusable.admh.application.conversation.ConversationSkillPrompts
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PromptOrderingTest {
    @Test fun chatKeepsCommonPrefixAcrossExecutionModes() {
        val language = AppPrompts.Common.language("zh")
        fun chat(final: Boolean, auto: Boolean, dangerous: Boolean) =
            AppPrompts.Agents.chat(language, "固定技能目录", final, auto, dangerous)
        val normal = chat(false, false, false)
        val automatic = chat(false, true, true)
        val final = chat(true, false, false)
        assertEquals(normal.substringBefore("【本轮能力】"), automatic.substringBefore("【本轮能力】"))
        assertEquals(normal.substringBefore("【本轮能力】"), final.substringBefore("【本轮能力】"))
        assertTrue(normal.contains("不附加泛泛的免责声明或可靠性提醒"))
        assertTrue(normal.contains("关键事实确有歧义"))
        assertTrue(normal.indexOf("【任务】") < normal.indexOf("【输出语言】"))
        assertTrue(normal.indexOf("固定技能目录") < normal.indexOf("【本轮能力】"))
        assertTrue(automatic.contains("全自动执行已启用"))
        assertTrue(final.contains("不再调用工具"))
    }

    @Test fun memoryAssistantAvoidsGenericDisclaimers() {
        val prompt = ConversationSkillPrompts.memoryAssistant()
        assertTrue(prompt.contains(AppPrompts.Common.noGenericCaveats))
        assertFalse(prompt.contains("记忆内容可能存在识别偏差"))
        assertTrue(prompt.contains("关键事实有实质歧义"))
    }

    @Test fun backgroundKeepsCommonPrefixAcrossTasks() {
        val language = AppPrompts.Common.language("zh")
        val first = AppPrompts.Agents.background(language, true, "first", true, "", "first rules")
        val second = AppPrompts.Agents.background(language, false, "second", false, "read", "second rules")
        assertEquals(first.substringBefore("【本次任务规则】"), second.substringBefore("【本次任务规则】"))
        assertTrue(first.indexOf("【执行边界】") < first.indexOf("【输出语言】"))
        assertTrue(first.contains("first rules"))
        assertTrue(second.contains("second rules"))
    }

    @Test fun languageAndIntakeKeepVariableValuesAfterFixedRules() {
        val zh = AppPrompts.Common.language("zh")
        val en = AppPrompts.Common.language("en")
        assertEquals(zh.substringBefore("Output language:"), en.substringBefore("Output language:"))
        val first = AppPrompts.Agents.intake(zh, "catalog one")
        val second = AppPrompts.Agents.intake(en, "catalog two")
        assertEquals(first.substringBefore("Output language:"), second.substringBefore("Output language:"))
        assertTrue(first.indexOf("【字段】") < first.indexOf("【输出语言】"))
        assertTrue(first.endsWith("catalog one"))
    }
}
