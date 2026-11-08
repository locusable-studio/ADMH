package com.locusable.cuip

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

class CuipVoiceService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == RESUME_AFTER_PERMISSION && isActiveService(this, android.content.ComponentName(this, CuipVoiceService::class.java))) {
            showSession(Bundle().apply { putBoolean("permissionDenied", intent.getBooleanExtra("permissionDenied", false)); putBoolean("resumeRecording", !intent.getBooleanExtra("permissionDenied", false)) }, 0)
        }
        return START_NOT_STICKY
    }

    companion object { const val RESUME_AFTER_PERMISSION = "com.locusable.cuip.RESUME_AFTER_PERMISSION" }
}

class CuipSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = CuipVoiceSession(this)
}
