package com.locusable.cuip.speech

import android.content.Context
import androidx.work.WorkerParameters
import com.locusable.cuip.data.index.VectorIndexWorker

class ContentVectorWorker(context: Context, parameters: WorkerParameters) : VectorIndexWorker(context, parameters)
