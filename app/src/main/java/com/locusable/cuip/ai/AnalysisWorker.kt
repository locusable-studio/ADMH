package com.locusable.cuip.ai

import android.content.Context
import androidx.work.WorkerParameters
import com.locusable.cuip.application.intake.IntakeWorker

class AnalysisWorker(context: Context, parameters: WorkerParameters) : IntakeWorker(context, parameters)
