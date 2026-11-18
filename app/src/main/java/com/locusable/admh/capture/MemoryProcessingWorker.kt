package com.locusable.admh.capture

import android.content.Context
import androidx.work.WorkerParameters

class MemoryProcessingWorker(context: Context, params: WorkerParameters) :
    com.locusable.admh.application.memory.MemoryProcessingWorker(context, params)
