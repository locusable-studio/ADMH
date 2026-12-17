package com.locusable.admh.ui.common

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.painterResource

@Composable
internal fun AppIcon(resource: Int, description: String? = null) {
    Icon(painterResource(resource), contentDescription = description)
}
