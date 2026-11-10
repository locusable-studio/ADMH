package com.locusable.cuip.ui.cards

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.locusable.cuip.R
import com.locusable.cuip.symbols.EmbeddingModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object ItemSymbols {
    @Volatile private var catalog: Map<String, Int>? = null
    fun catalog(context: Context): Map<String, Int> = catalog ?: synchronized(this) {
        catalog ?: context.assets.open("symbols/catalog.tsv").bufferedReader().useLines { lines ->
            lines.associate { line ->
                val parts = line.split('\t')
                parts[0] to parts[1].toInt(16)
            }
        }.also { catalog = it }
    }
    val font = FontFamily(Font(R.font.material_symbols_rounded))
}

@Composable
internal fun ItemSymbol(symbol: String, size: Dp = 24.dp, tint: Color = LocalContentColor.current) {
    val context = LocalContext.current.applicationContext
    val codepoint by produceState<Int?>(null, symbol) {
        value = if (symbol.startsWith(EmbeddingModelStore.VERSION + ":"))
            withContext(Dispatchers.IO) { ItemSymbols.catalog(context)[symbol.substringAfter(':')] }
        else null
    }
    if (codepoint != null) {
        val fontSize = with(LocalDensity.current) { size.toSp() }
        Box(Modifier.size(size).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            Text(String(Character.toChars(codepoint!!)), modifier = Modifier.wrapContentHeight(unbounded = true),
                color = tint, maxLines = 1, softWrap = false,
                style = TextStyle(fontFamily = ItemSymbols.font, fontSize = fontSize,
                    textAlign = TextAlign.Center, platformStyle = PlatformTextStyle(includeFontPadding = false)))
        }
    } else Icon(painterResource(R.drawable.symbol_package_2), null, Modifier.size(size), tint = tint)
}
