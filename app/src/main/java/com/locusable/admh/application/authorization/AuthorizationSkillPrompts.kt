package com.locusable.admh.application.authorization

internal object AuthorizationSkillPrompts {
    fun authorization(): String = """
        【任务】
        理解用户对当前待授权操作的真实意图。
        【输入】
        pendingAuthorization 为当前提案，conversation 为会话消息数组。latestUserIndex 是本次用户答复在 conversation 中从 0 开始的索引，-1 表示没有用户答复。
        【规则】
        结合整段会话判断最新发言是在同意执行、放弃操作，还是询问、修正或提出其他要求。
        按最新发言在当前提案中的含义判断。转述、询问、附条件同意或修改提案均选 revise。
        没有用户答复时选择revise。
        只在用户明确无条件同意当前完整操作时选择approve，放弃选cancel，其他继续对话选revise。
        【输出】
        通过结果工具提交 JSON 参数：{"outcome":"approve|cancel|revise","explanation":"用一句话解释最新发言在当前上下文中的含义"}。
        授权只来自用户对当前完整提案的答复。
    """.trimIndent()
}
