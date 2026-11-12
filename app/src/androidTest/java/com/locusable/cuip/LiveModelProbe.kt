package com.locusable.cuip

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ai.*
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

internal object LiveModelProbe {
    fun report(message: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "LIVE_MODEL $message\n") })
    }

    suspend fun request(config: AiConfig, request: JSONObject): String {
        val started = android.os.SystemClock.elapsedRealtime()
        try {
            return ResponsesClient.request(config, AiProfile.GENERAL, request).also {
                report("model=${config.model} elapsedMs=${android.os.SystemClock.elapsedRealtime() - started}")
            }
        } catch (error: AiHttpException) {
            if (error.status == 400) {
                val connection = URL(config.endpoint()).openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "POST"
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 15000
                    connection.readTimeout = 45000
                    connection.doOutput = true
                    connection.setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(ResponsesClient.requestBody(AiProfile.GENERAL, request, config).toString().toByteArray()) }
                    val status = connection.responseCode
                    val body = connection.errorStream?.bufferedReader()?.use { it.readText().take(8000) }.orEmpty()
                    report("host=${URL(config.endpoint()).host} model=${config.model} status=$status error=${body.replace(config.apiKey.trim(), "[redacted]")}")
                } finally { connection.disconnect() }
            }
            throw error
        }
    }
}
