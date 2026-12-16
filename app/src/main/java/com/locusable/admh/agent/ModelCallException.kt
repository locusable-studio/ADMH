package com.locusable.admh.agent

internal open class ModelCallException(message: String) : IllegalStateException(message)

internal class AgentRequestLimitException(limit: Int) : Exception("已达到每批 $limit 次模型请求上限")
