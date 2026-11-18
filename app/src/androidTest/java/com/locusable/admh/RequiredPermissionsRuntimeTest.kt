package com.locusable.admh

import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.capture.MemoryCapturePermissions
import com.locusable.admh.capture.canToggleMemoryCapture
import com.locusable.admh.capture.hasMemoryCapturePermissions
import com.locusable.admh.data.AppStorage
import com.locusable.admh.ui.theme.ThemePreference
import org.junit.Assert.*
import org.junit.Test

class RequiredPermissionsRuntimeTest {
    @Test fun currentStorageAccessIsPublishedAndProtectedReadsAreGated() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = AppStorage.available()
        val permissions = MemoryCapturePermissions.refresh(context)
        assertEquals(storage, permissions.storage)
        assertEquals(permissions, MemoryCapturePermissions.state.value)
        assertEquals(permissions.ready, hasMemoryCapturePermissions(context))
        if (!storage) {
            assertFalse(permissions.ready)
            assertFalse(canToggleMemoryCapture(context))
            ThemePreference.state(context)
            ThemePreference.modeState(context)
        }
    }
}
