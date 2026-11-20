package com.locusable.admh.application.intake

import com.locusable.admh.skill.SkillDefinition

internal object IntakeMemoryExtractionSkill {
    const val ID = "classify_extract"
    val definition = SkillDefinition(ID,
        "从用户录入中提取笔记、待办、物品、收支和测量记忆", IntakeSkillPrompts.intakeMemoryExtraction())
}
