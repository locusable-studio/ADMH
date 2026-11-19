package com.locusable.admh.domain.memory

import org.json.JSONObject

internal data class AudioTags(val emotion: String?, val event: String?) {
    fun json() = JSONObject().put("emotion", emotion).put("event", event)

    companion object {
        fun fromModel(emotion: String, event: String): AudioTags? =
            AudioTags(normalize(emotion), normalize(event)).takeIf { it.emotion != null || it.event != null }

        fun fromJson(json: JSONObject?): AudioTags? = json?.let {
            fromModel(it.optString("emotion", ""), it.optString("event", ""))
        }

        private fun normalize(value: String): String? =
            value.trim().removeSurrounding("<|", "|>").lowercase().takeIf { it.isNotEmpty() }
    }
}
