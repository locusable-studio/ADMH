package com.locusable.cuip

import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

class CuipVoiceService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        android.util.Log.d("CuipAssistant", "service ready")
        setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
    }

}

class CuipSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = CuipVoiceSession(this)
}
