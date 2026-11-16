package com.locusable.admh.speech

import androidx.annotation.Keep
import java.util.concurrent.atomic.AtomicBoolean

@Keep
object WhisperNative {
    init { System.loadLibrary("cuip-whisper") }
    external fun transcribe(path: String, audio: FloatArray, threads: Int, cancelled: AtomicBoolean): ByteArray
}
