package com.locusable.admh.capture

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class CaptureTileTest {
    private val state = AmbientRecorder.mutableState
    private val start = CaptureState(CapturePhase.Starting, tileRequest = "tap")

    @After fun reset() { state.value = CaptureState() }

    @Test fun foregroundRetryRequiresTheSameTapAndIsConsumedOnlyOnce() {
        state.value = start
        state.value = checkNotNull(AmbientRecorder.tileDenial("tap", SecurityException()))
        assertFalse(state.value.engaged)
        assertFalse(AmbientRecorder.consumeTileRetry(null))
        assertFalse(AmbientRecorder.consumeTileRetry("unrelated"))
        assertTrue(AmbientRecorder.consumeTileRetry("tap"))
        assertFalse(AmbientRecorder.consumeTileRetry("tap"))
    }

    @Test fun onlyBlockedTileStartsCanOpenHome() {
        state.value = start
        assertNull(AmbientRecorder.tileDenial(null, SecurityException()))
        assertNull(AmbientRecorder.tileDenial("stale", SecurityException()))
        assertNull(AmbientRecorder.tileDenial("tap", java.io.IOException()))
        assertNull(AmbientRecorder.tileDenial("tap", AmbientMicUnavailable("busy")))
        state.value = CaptureState(CapturePhase.Starting)
        assertNull(AmbientRecorder.tileDenial("tap", AmbientMicDenied()))
    }

    @Test fun stopDuringLaunchPreventsBothCaptureAndHomeRetry() {
        assertTrue(start.acceptsStart("tap"))
        assertFalse(start.acceptsStart("stale"))
        state.value = CaptureState(CapturePhase.Stopping)
        assertFalse(state.value.acceptsStart("tap"))
        assertNull(AmbientRecorder.tileDenial("tap", SecurityException()))
        assertFalse(state.value.awaitingTileStart("tap"))
    }

    @Test fun microphoneDenialAfterWaitingStillCompletesTheOriginalTap() {
        state.value = start.onMicrophone(CapturePhase.Waiting)
        assertTrue(state.value.awaitingTileStart("tap"))
        assertNull(state.value.blockedTileStart)
        val denied = assertThrows(AmbientMicDenied::class.java) {
            microphoneOperation { throw SecurityException() }
        }
        state.value = checkNotNull(AmbientRecorder.tileDenial("tap", denied))
        assertFalse(state.value.awaitingTileStart("tap"))
        assertTrue(AmbientRecorder.consumeTileRetry("tap"))
    }

    @Test fun firstAudioEndsTheTapEvenIfMicBecomesBusyAgain() {
        state.value = start.onMicrophone(CapturePhase.Recording).onMicrophone(CapturePhase.Waiting)
        assertFalse(state.value.awaitingTileStart("tap"))
        assertNull(AmbientRecorder.tileDenial("tap", AmbientMicDenied()))
        assertFalse(AmbientRecorder.consumeTileRetry("tap"))
    }

    @Test fun startingAndStoppingAreNotShownAsRecording() {
        assertFalse(CaptureState().tileActive)
        assertFalse(start.tileActive)
        assertTrue(CaptureState(CapturePhase.Recording).tileActive)
        assertTrue(CaptureState(CapturePhase.Waiting).tileActive)
        assertFalse(CaptureState(CapturePhase.Stopping).tileActive)
    }
}
