package com.locusable.admh.ai

import android.content.Context
import androidx.work.WorkerParameters
import com.locusable.admh.application.intake.IntakeWorker

class AnalysisWorker(context: Context, parameters: WorkerParameters) : IntakeWorker(context, parameters)
