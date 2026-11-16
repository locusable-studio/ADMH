package com.locusable.admh.speech

import android.content.Context
import androidx.work.WorkerParameters
import com.locusable.admh.data.index.VectorIndexWorker

class ContentVectorWorker(context: Context, parameters: WorkerParameters) : VectorIndexWorker(context, parameters)
