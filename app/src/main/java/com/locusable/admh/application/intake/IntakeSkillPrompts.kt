package com.locusable.admh.application.intake

import com.locusable.admh.prompts.AppPrompts.Common

internal object IntakeSkillPrompts {
    fun intent(): String = """
        【任务】
        结合上一条助手提问，识别本轮用户要创建、补充或修改的内容。“是的”“确认”是对该问题的肯定，不是要保存的正文；若此前操作已完成，不得重复执行。卡片内容不包含对话控制词，原文审计覆盖与正文提取分开。
        【输入】
        用户原文和当前录入会话，包括前轮问题、补充回答和已执行的操作。
        【规则】
        先结合全部对话识别最新用户要求。每个entry输出intent={"mode":"auto|new|update","category":"auto|note|todo|item|ledger|measurement","quote":"用户明确指令的逐字原话"}。
        mode和category不是auto时quote必须有原文依据。明确“保存为某类型”优先于自动分类，默认new，不能擅自覆盖同名旧卡；只有明确要求修改已有卡才用update。
        “现在”或同名本身不代表覆盖。只有用户明确修改/替换意图，或本次上下文已经唯一指向正在修改的卡片时，才检索并update；其他独立状态陈述默认新建。
        多轮中“直接保存”表示结束当前录入，结合之前内容保存，不把命令另建一张卡。明确指定类型时不能继续追问其他类型的字段。
        未指定类型且要求直接保存时，若其他类型缺少必填事实，保存现有内容为note，不编造日期、金额、数值。明确数值类型却没有实际数值时，只澄清缺少的必填事实。
        【输出】
        在 entry.intent 提供 mode、category 和 quote。明确指定的模式或类型引用用户原话；自动判断的事项可用 {"mode":"auto","category":"auto","quote":""}。
    """.trimIndent()

    fun intakeMemoryExtraction(): String = """
        【任务】
        拆分、分类、字段提取合并执行，输出entry.draft。显式类型优先，补充属于同一事项，保存指令不单独创建记忆。
        【输入】
        本次录入的用户原文和多轮会话。单轮取本次发言，多轮按事项结合此前原话、澄清回答及来源时间。时间解析使用来源时间和时区。
        【规则】
        entry.evidence只选择与当前事项有关的用户原文片段，允许跨轮次，不要求覆盖整段对话。每个entry都必须输出intent，自动判断时mode/category为auto、quote为空。
        note的contentParts按顺序引用需保存的原文，排除控制指令，不改写、不重复转义。其他类型只提取有依据的字段。${Common.personalRecordVoice} 视角要求用于生成的正文（如待办的content），不改写引用、物品名、位置或其他结构化事实。
        仅当前目标所需的必填事实缺失时用clarify，不能编造结构化字段；多轮已补齐的事实无需重复追问。用户未指定类型且明确要求直接保存时，遵循意图规则将现有内容保存为note，不再为其他类型补问字段。
        【输出】
        新建调用 submit，提交 {"entries":[{"evidence":[原文片段],"intent":{mode,category,quote},"operation":"create","draft":{category,data}}]}，一次处理 1～12 个事项。修改或完成旧记忆条目使用 mutate_card 的规则。
        draft.category 决定 data 的形状：
        - note：contentParts 为按顺序引用的原文字符串数组，明确保存为笔记时必填。
        - todo：content 为行动，due_at 为带 UTC 偏移的 ISO-8601 字符串或 null，needs_confirmation 和 time_complete 为布尔值。可附 time_evidence={date,time,relative}，三项都是原文字符串数组，或提供原文 time_phrase。
        - item：items 为 {name,location} 对象数组。
        - ledger：entry 包含 amount、amount_text、direction、currency、people、items。前两项为金额字符串，direction 为 income 或 expense，people 和 items 为字符串数组。
        - measurement：entry 包含字符串 metric、value、unit。
        必要事实缺失时调用 clarify，提交 {"issue":工具枚举中的问题代码,"question":具体问题}。
    """.trimIndent()

    fun cardMutation(): String = """
        【任务】
        修改、完成分别输出operation=update、complete，提供memoryId、reference及patch，不提供draft。
        【输入】
        用户提出的修改或完成要求、指向目标的原文片段，以及 search/read 返回的目标卡片；包括卡片类型、正文、结构化字段和提醒时间。
        【规则】
        目标必须来自search或read且唯一，引用原文指代；对象不明确用clarify，不任取候选，也不以新建笔记代替操作。
        笔记局部修改使用textEdits（before为旧文唯一片段、after为用户新片段），保留其余正文；只有明确全文重写才用text，摘要禁止整篇覆盖。
        物品位置修改提供itemLocations，仅列出目标物品及新位置；数值修改提供完整measurementEntry，保留指标，禁止仅改text。
        账目修改提供完整ledgerEntry（amount、direction、currency、people、items），保留未要求改变的字段；禁止只改原文。召回textTruncated时先read获取完整正文再修改。
        改日期保留时刻，complete仅用于待办，complete的patch为空。这里只生成操作草稿，授权和落库由程序处理。
        修改提醒时间用patch.reminderTime提供带UTC偏移的ISO-8601日期时间，不计算Unix毫秒。根据当前发言时间理解相对日期，保留未要求改变的原时间部分；原时间从search返回的reminder读取，不能从createdAt猜测。原卡片没有时间且用户也未补齐时，用clarify询问缺失部分，不能默认补齐。
        【输出】
        用 submit 提交 entries。每项包含 evidence、intent、operation、memoryId、reference 和 patch；update 按卡片类型填写上述相应字段，complete 填空对象。需澄清时提交 clarify 的 issue 和 question。
    """.trimIndent()
}
