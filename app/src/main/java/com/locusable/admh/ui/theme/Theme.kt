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
    @Synchronized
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
    primary = Color(0xFF0961C3), onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E8FF), onPrimaryContainer = Color(0xFF082F61),
    secondary = Color(0xFF465F7B), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD6E8FF), onSecondaryContainer = Color(0xFF174E89),
    tertiary = Color(0xFF006E60), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFC5F5E9), onTertiaryContainer = Color(0xFF003D34),
    background = Color(0xFFF9FBFE), onBackground = Color(0xFF19212B),
    surface = Color(0xFFF9FBFE), onSurface = Color(0xFF19212B),
    surfaceVariant = Color(0xFFEEF3F9), onSurfaceVariant = Color(0xFF536173),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFEEF3F9),
    surfaceContainer = Color(0xFFE9EFF6), surfaceContainerHigh = Color(0xFFE3EAF2),
    surfaceContainerHighest = Color(0xFFDDE5EF), surfaceDim = Color(0xFFD7DFEA),
    surfaceBright = Color(0xFFF9FBFE), outline = Color(0xFF707D8D), outlineVariant = Color(0xFFD9E2ED),
    inverseSurface = Color(0xFF2C3540), inverseOnSurface = Color(0xFFF1F5FA), inversePrimary = Color(0xFF9CCAFF)
)

internal val AdmhDarkColors = darkColorScheme(
    primary = Color(0xFF9CCAFF), onPrimary = Color(0xFF003264),
    primaryContainer = Color(0xFF183F6D), onPrimaryContainer = Color(0xFFD6E8FF),
    secondary = Color(0xFFB4CAE4), onSecondary = Color(0xFF1D334A),
    secondaryContainer = Color(0xFF183F6D), onSecondaryContainer = Color(0xFFD6E8FF),
    tertiary = Color(0xFF74DFCA), onTertiary = Color(0xFF003D34),
    tertiaryContainer = Color(0xFF005248), onTertiaryContainer = Color(0xFFC5F5E9),
    background = Color(0xFF11151B), onBackground = Color(0xFFE7EDF5),
    surface = Color(0xFF11151B), onSurface = Color(0xFFE7EDF5),
    surfaceVariant = Color(0xFF303A47), onSurfaceVariant = Color(0xFFB5C1D1),
    surfaceContainerLowest = Color(0xFF0C1016), surfaceContainerLow = Color(0xFF1D242D),
    surfaceContainer = Color(0xFF222A34), surfaceContainerHigh = Color(0xFF2A333E),
    surfaceContainerHighest = Color(0xFF333D49), surfaceDim = Color(0xFF11151B),
    surfaceBright = Color(0xFF39434F), outline = Color(0xFF909EAF), outlineVariant = Color(0xFF35404D),
    inverseSurface = Color(0xFFE7EDF5), inverseOnSurface = Color(0xFF2C3540), inversePrimary = Color(0xFF0961C3)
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
