package com.locusable.admh.ui.cards

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import kotlin.math.cos

@Composable
internal fun ClassificationIndicator(size: Dp = 20.dp, color: Color = LocalContentColor.current) {
    val transition = rememberInfiniteTransition(label = "classification")
    val phase = transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
        label = "classificationDots")
    Canvas(Modifier.size(size).semantics { contentDescription = appText(R.string.classifying) }) {
        repeat(3) { index ->
            val pulse = ((cos((phase.value - index / 3f) * 2 * Math.PI) + 1) / 2).toFloat()
            drawCircle(color.copy(alpha = color.alpha * (0.3f + pulse * 0.7f)),
                radius = this.size.width / 10f,
                center = Offset(this.size.width * (index + 1) / 4f, this.size.height / 2f))
        }
    }
}
