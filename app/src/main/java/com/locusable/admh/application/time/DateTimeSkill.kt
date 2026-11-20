package com.locusable.admh.application.time


import com.locusable.admh.skill.SkillDefinition

internal object DateTimeSkill {
    val definition = SkillDefinition("resolve_datetime",
        "根据来源发言时间和上下文提取日期时刻，判断待办时间是否明确", TimeSkillPrompts.dateTime())
}
