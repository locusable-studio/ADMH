package com.locusable.admh.capture

import org.junit.Assert.*
import org.junit.Test

class RequiredPermissionsTest {
    @Test fun eachRequiredPermissionIndependentlyBlocksReadiness() {
        assertFalse(RequiredPermissions(storage = false, microphone = true, battery = true).ready)
        assertFalse(RequiredPermissions(storage = true, microphone = false, battery = true).ready)
        assertFalse(RequiredPermissions(storage = true, microphone = true, battery = false).ready)
        assertTrue(RequiredPermissions(storage = true, microphone = true, battery = true).ready)
    }

    @Test fun revokingStorageOrBatteryInvalidatesPreviouslyReadyState() {
        val granted = RequiredPermissions(true, true, true)
        assertFalse(granted.copy(storage = false).ready)
        assertFalse(granted.copy(battery = false).ready)
        assertTrue(granted.copy(storage = true, battery = true).ready)
    }
}
