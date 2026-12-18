package com.locusable.admh.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingPermissionsTest {
    @Test fun setupAndRecordingRequireOnlyStorageMicrophoneAndBatteryAccess() {
        val required = RequiredPermissions(storage = true, microphone = true, battery = true)
        assertTrue(required.ready)
        assertFalse(required.copy(storage = false).ready)
        assertFalse(required.copy(microphone = false).ready)
        assertFalse(required.copy(battery = false).ready)
    }
}
