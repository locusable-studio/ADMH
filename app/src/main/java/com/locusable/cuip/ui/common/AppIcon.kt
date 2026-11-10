package com.locusable.cuip.ui.common

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import com.locusable.cuip.speech.*

@Composable
internal fun AppIcon(resource: Int, description: String? = null) {
    Icon(painterResource(resource), contentDescription = description)
}

internal fun durationLabel(milliseconds: Int): String = "%d:%02d".format(milliseconds / 60000, milliseconds / 1000 % 60)
