package com.locusable.admh.ui.settings

import androidx.compose.runtime.Composable
import com.locusable.admh.R
import com.locusable.admh.appText

@Composable
internal fun CapturePrerequisites(speechMissing: Boolean, permissions: com.locusable.admh.capture.RequiredPermissions, onOpen: (String) -> Unit) {
    if (!speechMissing && permissions.ready) return
    SettingsGroup {
        if (speechMissing) SettingsRow(appText(R.string.speech_model), appText(R.string.capture_model_required), R.drawable.ic_mic) {
            onOpen("语音模型")
        }
        if (!permissions.ready) {
            val missing = buildList {
                if (!permissions.storage) add(appText(R.string.storage_access_title))
                if (!permissions.microphone) add(appText(R.string.microphone))
                if (!permissions.battery) add(appText(R.string.battery_optimization_permission))
            }.joinToString(if (com.locusable.admh.AppLanguage.locale().language == "zh") "、" else ", ")
            SettingsRow(appText(R.string.permissions), appText(R.string.capture_permissions_hint, missing), R.drawable.ic_nav_permission) {

                onOpen("权限")
            }
        }
    }
}
