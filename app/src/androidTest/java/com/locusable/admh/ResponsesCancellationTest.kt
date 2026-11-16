package com.locusable.admh

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesClient
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ResponsesCancellationTest {
    @Test fun blockedHandshakeDoesNotDelayAgentDeadline() = runBlocking {
        ServerSocket(0).use { server ->
            val accepted = CountDownLatch(1)
            val release = CountDownLatch(1)
            val thread = Thread {
                server.accept().use {
                    accepted.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            }.apply { start() }
            try {
                val start = android.os.SystemClock.elapsedRealtime()
                val result = withTimeoutOrNull(1000) {
                    ResponsesClient.request(AiConfig("https://127.0.0.1:${server.localPort}", "test-only", "test"),
                        AiProfile.GENERAL, JSONObject().put("input", "test"))
                }
                assertNull(result)
                assertTrue(accepted.await(1, TimeUnit.SECONDS))
                assertTrue(android.os.SystemClock.elapsedRealtime() - start < 3000)
            } finally { release.countDown(); thread.join(6000) }
        }
    }
}
