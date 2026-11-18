package com.locusable.admh.application.intake

import com.locusable.admh.prompts.AppPrompts

import com.locusable.admh.skill.SkillDefinition

internal object DateTimeSkill {
    val definition = SkillDefinition("resolve_datetime", AppPrompts.Skills.description("resolve_datetime"), AppPrompts.Skills.dateTime())
}
