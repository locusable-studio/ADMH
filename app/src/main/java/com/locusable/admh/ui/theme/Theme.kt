package com.locusable.admh.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow

internal enum class ThemeMode(val label: String) { SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色") }

internal object ThemePreference {
    private val dynamic = MutableStateFlow(true)
    private val mode = MutableStateFlow(ThemeMode.SYSTEM)
    private var initialized = false
    fun state(context: Context): MutableStateFlow<Boolean> {
        if (!initialized && com.locusable.admh.data.AppStorage.available()) {
            dynamic.value = com.locusable.admh.data.settings.StoragePreferences.get(context, "appearance").getBoolean("dynamic", true)
            mode.value = runCatching { ThemeMode.valueOf(com.locusable.admh.data.settings.StoragePreferences.get(context, "appearance").getString("mode", "SYSTEM")!!) }.getOrDefault(ThemeMode.SYSTEM)
            initialized = true
        }
        return dynamic
    }
    fun modeState(context: Context): MutableStateFlow<ThemeMode> {
        state(context)
        return mode
    }
    fun setMode(context: Context, value: ThemeMode) {
        modeState(context)
        com.locusable.admh.data.settings.StoragePreferences.get(context, "appearance").edit().putString("mode", value.name).apply()
        mode.value = value
    }
    fun setDynamic(context: Context, enabled: Boolean) {
        com.locusable.admh.data.settings.StoragePreferences.get(context, "appearance").edit().putBoolean("dynamic", enabled).apply()
        state(context).value = enabled
    }
}

internal val AdmhLightColors = lightColorScheme(
    primary = Color(0xFF756B9E), onPrimary = Color.White,
    primaryContainer = Color(0xFFE8DFF8), onPrimaryContainer = Color(0xFF241B3E),
    secondary = Color(0xFF625B71), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE8E0F2), onSecondaryContainer = Color(0xFF211B2D),
    tertiary = Color(0xFF79576B), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFD8E9), onTertiaryContainer = Color(0xFF301322),
    background = Color(0xFFF9F9FA), onBackground = Color(0xFF1B1C1E),
    surface = Color(0xFFF9F9FA), onSurface = Color(0xFF1B1C1E),
    surfaceVariant = Color(0xFFE5E5E8), onSurfaceVariant = Color(0xFF494A4F),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF1F1F3),
    surfaceContainer = Color(0xFFEBEBEE), surfaceContainerHigh = Color(0xFFE5E5E9),
    surfaceContainerHighest = Color(0xFFE0E0E4), surfaceDim = Color(0xFFDADADD),
    surfaceBright = Color(0xFFF9F9FA), outline = Color(0xFF76777D), outlineVariant = Color(0xFFCACACF),
    inverseSurface = Color(0xFF322F36), inverseOnSurface = Color(0xFFF5EFF8), inversePrimary = Color(0xFFCFC0EF)
)

internal val AdmhDarkColors = darkColorScheme(
    primary = Color(0xFFCFC0EF), onPrimary = Color(0xFF362B50),
    primaryContainer = Color(0xFF4D4267), onPrimaryContainer = Color(0xFFE8DFF8),
    secondary = Color(0xFFCCC2DB), onSecondary = Color(0xFF332D40),
    secondaryContainer = Color(0xFF4A4358), onSecondaryContainer = Color(0xFFE8E0F2),
    tertiary = Color(0xFFE9B9D0), onTertiary = Color(0xFF482639),
    tertiaryContainer = Color(0xFF603D51), onTertiaryContainer = Color(0xFFFFD8E9),
    background = Color(0xFF161719), onBackground = Color(0xFFE5E5E8),
    surface = Color(0xFF161719), onSurface = Color(0xFFE5E5E8),
    surfaceVariant = Color(0xFF494A4F), onSurfaceVariant = Color(0xFFCACACF),
    surfaceContainerLowest = Color(0xFF101113), surfaceContainerLow = Color(0xFF212224),
    surfaceContainer = Color(0xFF222325), surfaceContainerHigh = Color(0xFF2C2D31),
    surfaceContainerHighest = Color(0xFF36373B), surfaceDim = Color(0xFF161719),
    surfaceBright = Color(0xFF3B3C40), outline = Color(0xFF93949B), outlineVariant = Color(0xFF494A4F),
    inverseSurface = Color(0xFFE5E5E8), inverseOnSurface = Color(0xFF322F36), inversePrimary = Color(0xFF675B8B)
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AdmhTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dynamic by ThemePreference.state(context).collectAsState()
    val mode by ThemePreference.modeState(context).collectAsState()
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    SideEffect {
        (context as? android.app.Activity)?.window?.let { window ->
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    val colors = if (dynamic && Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (dark) AdmhDarkColors else AdmhLightColors
    val surfaces = if (dark) AdmhDarkColors else AdmhLightColors
    val palette = colors.copy(
        background = surfaces.background, onBackground = surfaces.onBackground,
        surface = surfaces.surface, onSurface = surfaces.onSurface,
        surfaceVariant = surfaces.surfaceVariant, onSurfaceVariant = surfaces.onSurfaceVariant,
        surfaceContainerLowest = surfaces.surfaceContainerLowest,
        surfaceContainerLow = surfaces.surfaceContainerLow, surfaceContainer = surfaces.surfaceContainer,
        surfaceContainerHigh = surfaces.surfaceContainerHigh, surfaceContainerHighest = surfaces.surfaceContainerHighest,
        surfaceDim = surfaces.surfaceDim, surfaceBright = surfaces.surfaceBright,
        outline = surfaces.outline, outlineVariant = surfaces.outlineVariant,
    )
    MaterialExpressiveTheme(colorScheme = palette, typography = Typography, shapes = androidx.compose.material3.Shapes(), content = content)
}
