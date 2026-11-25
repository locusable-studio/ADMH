package com.locusable.admh.ui.cards

import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText

@Composable
internal fun ClassificationIndicator(size: Dp = 20.dp, color: Color = LocalContentColor.current) {
    CircularProgressIndicator(modifier = Modifier.size(size).semantics {
        contentDescription = appText(R.string.classifying)
    }, color = color, strokeWidth = 2.dp)
}
