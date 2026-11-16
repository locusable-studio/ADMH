package com.locusable.admh

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.service.voice.VoiceInteractionService
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class AssistEntryTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun applicationHasNoSystemVoiceEntry() {
        val pm = context.packageManager
        for (type in listOf(CuipRecognitionService::class.java, CuipVoiceService::class.java, CuipSessionService::class.java)) {
            assertThrows(PackageManager.NameNotFoundException::class.java) {
                pm.getServiceInfo(ComponentName(context, type), 0)
            }
        }
        assertNull(pm.resolveService(Intent(VoiceInteractionService.SERVICE_INTERFACE).setPackage(context.packageName), 0))
        assertTrue(pm.queryIntentActivities(Intent(Intent.ACTION_ASSIST).setPackage(context.packageName), 0).isEmpty())
    }

    @Test fun backgroundCaptureIsPrivateMicrophoneService() {
        val service = context.packageManager.getServiceInfo(
            ComponentName(context, com.locusable.admh.capture.AmbientCaptureService::class.java), 0)
        assertFalse(service.exported)
        assertEquals(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, service.foregroundServiceType)
    }

    @Test fun newShowSupersedesUnfinishedDismissal() {
        instrumentation.runOnMainSync {
            val session = CuipVoiceSession(context)
            fun closing(): Boolean = session.javaClass.getDeclaredMethod("getCloseRequested").apply {
                isAccessible = true
            }.invoke(session) as Boolean
            session.onCreate()
            try {
                session.onShow(null, 0)
                val previousGeneration = session.javaClass.getDeclaredMethod("getGeneration").apply {
                    isAccessible = true
                }.invoke(session) as Int
                session.onBackPressed()
                assertTrue(closing())
                session.onShow(null, 0)
                assertFalse("新唤起必须撤销尚未完成的关闭请求", closing())
                session.javaClass.getDeclaredMethod("finishDismissal", Int::class.javaPrimitiveType).apply {
                    isAccessible = true
                }.invoke(session, previousGeneration)
                assertFalse(closing())
                assertEquals(Lifecycle.State.RESUMED, session.lifecycle.currentState)
            } finally {
                session.onHide()
                session.onDestroy()
            }
        }
    }

    @Test fun sessionCanHideAndReopenWithoutDestroyingItsLifecycle() {
        instrumentation.runOnMainSync {
            val session = CuipVoiceSession(context)
            session.onCreate()
            assertEquals(Lifecycle.State.CREATED, session.lifecycle.currentState)
            repeat(5) {
                session.onShow(null, 0)
                assertEquals(Lifecycle.State.RESUMED, session.lifecycle.currentState)
                session.onHide()
                assertEquals(Lifecycle.State.CREATED, session.lifecycle.currentState)
            }
            session.onShow(null, 0)
            assertEquals(Lifecycle.State.RESUMED, session.lifecycle.currentState)
            session.onHide()
            session.onDestroy()
            assertEquals(Lifecycle.State.DESTROYED, session.lifecycle.currentState)
        }
    }
}
