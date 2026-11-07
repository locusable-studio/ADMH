package com.locusable.cuip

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

    @Test fun assistantUsesProtectedServiceInsteadOfActivity() {
        val pm = context.packageManager
        val service = pm.getServiceInfo(ComponentName(context, CuipVoiceService::class.java), PackageManager.GET_META_DATA)
        assertEquals("android.permission.BIND_VOICE_INTERACTION", service.permission)
        assertTrue(service.exported)
        assertTrue(service.processName.endsWith(":assistant"))
        assertNotNull(pm.resolveService(Intent(VoiceInteractionService.SERVICE_INTERFACE).setPackage(context.packageName), 0))
        assertTrue(pm.queryIntentActivities(Intent(Intent.ACTION_ASSIST).setPackage(context.packageName), 0).isEmpty())
        val session = pm.getServiceInfo(ComponentName(context, CuipSessionService::class.java), 0)
        assertEquals("android.permission.BIND_VOICE_INTERACTION", session.permission)
        assertEquals(context.packageName, session.processName)
    }

    @Test fun sessionCanHideAndReopenWithoutDestroyingItsLifecycle() {
        instrumentation.runOnMainSync {
            val session = CuipVoiceSession(context)
            session.onCreate()
            assertEquals(Lifecycle.State.CREATED, session.lifecycle.currentState)
            session.onShow(null, 0)
            assertEquals(Lifecycle.State.RESUMED, session.lifecycle.currentState)
            session.onHide()
            assertEquals(Lifecycle.State.CREATED, session.lifecycle.currentState)
            session.onShow(null, 0)
            assertEquals(Lifecycle.State.RESUMED, session.lifecycle.currentState)
            session.onHide()
            session.onDestroy()
            assertEquals(Lifecycle.State.DESTROYED, session.lifecycle.currentState)
        }
    }
}
