package com.locusable.admh.widget

import android.content.Context
import android.os.Build
import android.widget.RemoteViews
import com.locusable.admh.R
import com.locusable.admh.ui.theme.ThemeMode
import com.locusable.admh.ui.theme.ThemePreference

internal class WidgetTheme(private val mode: ThemeMode = ThemeMode.SYSTEM, dynamic: Boolean = false) {
    constructor(context: Context) : this(ThemePreference.modeState(context).value, ThemePreference.state(context).value)

    private fun resource(system: Int, light: Int, dark: Int) = when (mode) {
        ThemeMode.SYSTEM -> system
        ThemeMode.LIGHT -> light
        ThemeMode.DARK -> dark
    }

    private val foreground = resource(R.color.widget_foreground, R.color.widget_foreground_light, R.color.widget_foreground_dark)
    private val secondary = resource(R.color.widget_secondary, R.color.widget_secondary_light, R.color.widget_secondary_dark)
    private val accent = if (dynamic && Build.VERSION.SDK_INT >= 31)
        resource(R.color.widget_dynamic_accent, R.color.widget_dynamic_accent_light, R.color.widget_dynamic_accent_dark)
    else resource(R.color.widget_accent, R.color.widget_accent_light, R.color.widget_accent_dark)
    private val iconSurface = if (dynamic && Build.VERSION.SDK_INT >= 31)
        resource(R.color.widget_dynamic_icon, R.color.widget_dynamic_icon_light, R.color.widget_dynamic_icon_dark)
    else resource(R.color.widget_icon_surface, R.color.widget_icon_surface_light, R.color.widget_icon_surface_dark)

    fun layout(normal: Int, fixed: Int) = if (Build.VERSION.SDK_INT < 31 && mode != ThemeMode.SYSTEM) fixed else normal

    // Keep resource IDs in cached views so the launcher can resolve night mode and wallpaper changes.
    private fun RemoteViews.text(context: Context, id: Int, color: Int) {
        if (Build.VERSION.SDK_INT >= 31) setColor(id, "setTextColor", color)
        else if (mode != ThemeMode.SYSTEM) setTextColor(id, context.getColor(color))
    }

    fun panel(context: Context, views: RemoteViews, size: WidgetSize) = with(views) {
        setInt(android.R.id.background, "setBackgroundResource",
            resource(R.drawable.widget_panel, R.drawable.widget_panel_light, R.drawable.widget_panel_dark))
        if (Build.VERSION.SDK_INT >= 31) {
            setColorStateList(R.id.widget_icon, "setBackgroundTintList", iconSurface)
            setColorStateList(R.id.widget_icon, "setImageTintList", accent)
        } else if (mode != ThemeMode.SYSTEM) {
            setInt(R.id.widget_icon, "setBackgroundResource",
                resource(R.drawable.widget_icon_panel, R.drawable.widget_icon_panel_light, R.drawable.widget_icon_panel_dark))
            setInt(R.id.widget_icon, "setColorFilter", context.getColor(accent))
        }
        text(context, R.id.widget_empty, secondary)
        if (!size.singleRow) {
            text(context, R.id.widget_title, foreground)
            text(context, R.id.widget_date, secondary)
        }
    }

    fun row(context: Context, views: RemoteViews, child: Boolean) = with(views) {
        text(context, R.id.widget_item_title, if (child) secondary else foreground)
        text(context, R.id.widget_item_date, if (child) secondary else accent)
    }
}
