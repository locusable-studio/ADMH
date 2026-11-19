package com.locusable.admh.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import com.locusable.admh.R

internal enum class HighlightColor(val label: Int, private val light: Long, private val dark: Long) {
    RED(R.string.highlight_red, 0xFFB51D2D, 0xFFFF8F91),
    ORANGE(R.string.highlight_orange, 0xFFA44900, 0xFFFFAE64),
    YELLOW(R.string.highlight_yellow, 0xFF795A00, 0xFFFFDA57),
    GREEN(R.string.highlight_green, 0xFF13733B, 0xFF75D999),
    BLUE(R.string.highlight_blue, 0xFF006595, 0xFF74CEFF),
    INDIGO(R.string.highlight_indigo, 0xFF4146A5, 0xFFA5A9FF),
    PURPLE(R.string.highlight_purple, 0xFF872D9D, 0xFFE9A5F2);

    fun color(darkTheme: Boolean): Color = Color(if (darkTheme) dark else light)
}

internal val LocalHighlightVocabulary = compositionLocalOf<Map<String, String>> { emptyMap() }

@Composable
internal fun highlightDarkTheme(): Boolean = MaterialTheme.colorScheme.surface.luminance() < .5f

internal fun AnnotatedString.Builder.addVocabularyHighlights(
    text: String,
    terms: Map<String, String>,
    darkTheme: Boolean,
    offset: Int = 0,
) {
    terms.forEach { (term, colorName) ->
        val color = HighlightColor.entries.firstOrNull { it.name == colorName } ?: return@forEach
        val style = SpanStyle(color = color.color(darkTheme))
        literalMatchRanges(text, term).forEach { range ->
            addStyle(style, offset + range.first, offset + range.last + 1)
        }
    }
}
