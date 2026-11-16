package com.locusable.admh

import android.os.Build
import android.util.Log
import androidx.compose.material3.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MaterialContrastTest {
    @Test fun textRolesRemainReadableInLightAndDarkSchemes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val schemes = mutableListOf("brand-light" to com.locusable.admh.ui.theme.CuipLightColors, "brand-dark" to com.locusable.admh.ui.theme.CuipDarkColors)
        if (Build.VERSION.SDK_INT >= 31) {
            schemes += "dynamic-light" to dynamicLightColorScheme(context)
            schemes += "dynamic-dark" to dynamicDarkColorScheme(context)
        }
        for ((name, scheme) in schemes) {
            fun check(label: String, foreground: Color, background: Color) {
                val contrast = ColorUtils.calculateContrast(foreground.toArgb(), background.toArgb())
                Log.i("CuipContrast", "$name $label: $contrast")
                assertTrue("$name $label contrast=$contrast", contrast >= 4.5)
            }
            check("primary-button", scheme.onPrimary, scheme.primary)
            check("status-error", scheme.onErrorContainer, scheme.errorContainer)
            check("body", scheme.onSurface, scheme.surface)
            check("todo-label", scheme.onSurfaceVariant, scheme.surfaceContainerHigh)
            check("card-body", scheme.onSurface, scheme.surfaceContainerHighest)
            check("card-time", scheme.onSurfaceVariant, scheme.surfaceContainerHighest)
            check("secondary-text", scheme.onSurfaceVariant, scheme.surface)
            check("sheet-text", scheme.onSurface, scheme.surfaceContainerLow)
            check("sheet-error", scheme.error, scheme.surfaceContainerLow)
            check("play-button", scheme.onSecondaryContainer, scheme.secondaryContainer)
            check("record-button", scheme.onPrimaryContainer, scheme.primaryContainer)
            check("dialog", scheme.onSurfaceVariant, scheme.surfaceContainerHigh)
        }
    }
}
