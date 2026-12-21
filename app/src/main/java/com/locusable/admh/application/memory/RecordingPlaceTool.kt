package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.mentionsEntity
import com.locusable.admh.location.CityCatalog
import com.locusable.admh.location.JournalPlaces
import com.locusable.admh.location.LocationPreference
import com.locusable.admh.location.RecordedCity
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

internal fun RecordedCity.forChat(chinese: Boolean, time: ConversationTime, catalog: CityCatalog) =
    JSONObject().put("block_id", blockId).put("source_time", time.local(at))
        .apply { catalog.chatLabel(city, chinese)?.let { put("recorded_near", it) } }

internal fun recordingPlaceRange(time: ConversationTime, args: JSONObject): Pair<Long, Long> {
    val range = time.bounds()
    require(args.optString("city").isNotBlank() || args.optString("place").isNotBlank() || range.first > 0L) {
        "请限定地点或日期范围。"
    }
    return range
}

private fun canQueryPlaces(context: Context) = LocationPreference.enabledAt(context) != 0L &&
    LocationPreference.permitted(context)

internal fun checkRecordingPlaceRequest(request: String, city: String, place: String, clarification: String? = null) {
    fun mentioned(name: String) = name.isNotBlank() && (mentionsEntity(request,name) || mentionsEntity(clarification.orEmpty(),name))
    require(city.isEmpty() || mentioned(city) || mentioned(city.removeSuffix("市"))) {
        "城市名必须来自当前请求，请使用用户原话。"
    }
    require(place.isEmpty() || (place.length >= 2 && mentioned(place))) {
        "只能按用户在当前请求中指定的区县、街道、道路或场所查询。"
    }
}

internal fun recordingPlaceTool(context: Context, time: ConversationTime, currentRequest: () -> String,
    clarification: () -> String?, authorize: suspend (JSONObject) -> Boolean, progress: (String) -> Unit): ToolDefinition<JSONObject> {
    val permissions = mutableMapOf<String,Boolean>()
    return ToolDefinition(JsonSchema.obj(
        "city" to JsonSchema.string().put("maxLength", 100).put("description","可选的城市名，如深圳市"),
        "place" to JsonSchema.string().put("minLength", 2).put("maxLength", 100)
            .put("description","用户指定的区县、街道、道路或场所名，在本机匹配，如南山区、粤海街道或腾讯滨海大厦"),
        "offset" to JSONObject().put("type","integer").put("minimum",0).put("maximum",10000),
        required = emptyList()),
        "仅在用户问录音地点或按所在地回忆时使用。按地点或时间筛选录音关联的日记。返回原文时间、日记 ID 和录音时手机附近的城市。只描述录音位置，不推断人物行踪。") { args ->
        val city = args.optString("city").trim()
        val place = args.optString("place").trim()
        checkRecordingPlaceRequest(currentRequest(), city, place, clarification())
        val range = recordingPlaceRange(time, args)
        progress(appText(R.string.j_find_places))
        val offset = args.optInt("offset")
        if (!canQueryPlaces(context)) {
            JSONObject().put("available",false)
        } else {
            val scope = JSONObject().put("current",currentRequest()).put("clarification",clarification())
                .put("city",city).put("place",place)
            // Never expose recorded places to the model deciding access. Reuse the decision for paging.
            require(permissions.getOrPut(scope.toString()) { authorize(scope) }) {
                "用户未明确要求使用录音位置，请用分类、日记或原文回答。"
            }
            if (!canQueryPlaces(context)) return@ToolDefinition JSONObject().put("available",false)
            val rows = JournalPlaces.search(context, range, city, offset + 11, place)
            if (!canQueryPlaces(context)) return@ToolDefinition JSONObject().put("available",false)
            val zh = AppLanguage.locale().language == "zh"
            val catalog = CityCatalog.get(context)
            val batch = rows.drop(offset).take(10)
            JSONObject().put("available",true).put("query_range",time.describe(range))
                .put("matches", JSONArray(batch.map { it.forChat(zh, time, catalog) }))
                .put("has_more",rows.size > offset + batch.size).put("next_offset",offset + batch.size)
        }
    }
}
