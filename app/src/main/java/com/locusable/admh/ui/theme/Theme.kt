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
    private val dynamic = MutableStateFlow(false)
    private val mode = MutableStateFlow(ThemeMode.SYSTEM)
    private var initialized = false
    fun state(context: Context): MutableStateFlow<Boolean> {
        if (!initialized && com.locusable.admh.data.AppStorage.available()) {
            dynamic.value = com.locusable.admh.data.settings.StoragePreferences.get(context, "appearance").getBoolean("dynamic", false)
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
    primary = Color(0xFF654B9D), onPrimary = Color.White,
    primaryContainer = Color(0xFFE9DEFE), onPrimaryContainer = Color(0xFF241B3E),
    secondary = Color(0xFF625B71), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE9DEFE), onSecondaryContainer = Color(0xFF654B9D),
    tertiary = Color(0xFF79576B), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFD8E9), onTertiaryContainer = Color(0xFF301322),
    background = Color(0xFFFCFAFF), onBackground = Color(0xFF211F26),
    surface = Color(0xFFFCFAFF), onSurface = Color(0xFF211F26),
    surfaceVariant = Color(0xFFF2EFF7), onSurfaceVariant = Color(0xFF686371),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF2EFF7),
    surfaceContainer = Color(0xFFF2EFF7), surfaceContainerHigh = Color(0xFFE5E5E9),
    surfaceContainerHighest = Color(0xFFE0E0E4), surfaceDim = Color(0xFFDADADD),
    surfaceBright = Color(0xFFFCFAFF), outline = Color(0xFF76777D), outlineVariant = Color(0xFFE4DFEA),
    inverseSurface = Color(0xFF322F36), inverseOnSurface = Color(0xFFF5EFF8), inversePrimary = Color(0xFFD2BCFF)
)

internal val AdmhDarkColors = darkColorScheme(
    primary = Color(0xFFD2BCFF), onPrimary = Color(0xFF362B50),
    primaryContainer = Color(0xFF493569), onPrimaryContainer = Color(0xFFE9DEFE),
    secondary = Color(0xFFCCC2DB), onSecondary = Color(0xFF332D40),
    secondaryContainer = Color(0xFF493569), onSecondaryContainer = Color(0xFFE9DEFE),
    tertiary = Color(0xFFE9B9D0), onTertiary = Color(0xFF482639),
    tertiaryContainer = Color(0xFF603D51), onTertiaryContainer = Color(0xFFFFD8E9),
    background = Color(0xFF151419), onBackground = Color(0xFFEBE7F1),
    surface = Color(0xFF151419), onSurface = Color(0xFFEBE7F1),
    surfaceVariant = Color(0xFF686371), onSurfaceVariant = Color(0xFFBDB6C9),
    surfaceContainerLowest = Color(0xFF101113), surfaceContainerLow = Color(0xFF25232C),
    surfaceContainer = Color(0xFF25232C), surfaceContainerHigh = Color(0xFF2C2D31),
    surfaceContainerHighest = Color(0xFF36373B), surfaceDim = Color(0xFF151419),
    surfaceBright = Color(0xFF3B3C40), outline = Color(0xFF93949B), outlineVariant = Color(0xFF37343F),
    inverseSurface = Color(0xFFEBE7F1), inverseOnSurface = Color(0xFF322F36), inversePrimary = Color(0xFF675B8B)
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
