package com.locusable.admh.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BulletSpan
import android.text.style.LeadingMarginSpan
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.core.net.toUri
import com.locusable.admh.MainActivity
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.memory.JournalHeading
import com.locusable.admh.data.memory.JournalStore
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.ui.memory.displayJournalText
import com.locusable.admh.ui.memory.formatClock
import com.locusable.admh.ui.memory.journalTree
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking

class JournalWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isNotEmpty()) WidgetDayRefreshWorker.schedule(context)
        ids.forEach { id -> updateJournalWidget(context, manager, id) }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        updateJournalWidget(context, manager, id)
    }
}

@Suppress("DEPRECATION")
internal fun refreshJournalWidgets(context: Context) {
    val manager = AppWidgetManager.getInstance(context)
    val ids = manager.getAppWidgetIds(ComponentName(context, JournalWidget::class.java))
    if (ids.isNotEmpty()) manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
}

internal enum class WidgetSize(val width: Int, val height: Int) {
    COMPACT(110, 54), STRIP(154, 54), SLIM(110, 108), NARROW(154, 108),
    STANDARD(228, 108), EXPANDED(228, 180);

    val singleRow get() = this == COMPACT || this == STRIP
    val inlineTime get() = this == STANDARD || this == EXPANDED

    companion object {
        fun forBounds(width: Int, height: Int) =
            entries.lastOrNull { width >= it.width && height >= it.height } ?: COMPACT
    }
}

@Suppress("DEPRECATION")
private fun updateJournalWidget(context: Context, manager: AppWidgetManager, id: Int) {
    val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
    val open = Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_JOURNAL).addFlags(flags)
    val openList = PendingIntent.getActivity(context, id, open,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val item = Intent(context, MainActivity::class.java).setAction("${MainActivity.ACTION_OPEN_JOURNAL}.ITEM").addFlags(flags)
    val openItem = PendingIntent.getActivity(context, id, item,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
    fun layout(size: WidgetSize): RemoteViews {
        val adapter = Intent(context, MemoryWidgetListService::class.java)
            .setData("admh-widget://journal/$id/${size.name}".toUri())
        return journalWidgetLayout(context, size).apply {
            setRemoteAdapter(R.id.widget_list, adapter)
            setOnClickPendingIntent(R.id.widget_heading, openList)
            setOnClickPendingIntent(R.id.widget_empty, openList)
            setPendingIntentTemplate(R.id.widget_list, openItem)
        }
    }
    val view = if (Build.VERSION.SDK_INT >= 31) {
        RemoteViews(WidgetSize.entries.associate { SizeF(it.width.toFloat(), it.height.toFloat()) to layout(it) })
    } else {
        val options = manager.getAppWidgetOptions(id)
        val portrait = WidgetSize.forBounds(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 180),
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 148))
        val landscape = WidgetSize.forBounds(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 180),
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 148))
        if (portrait == landscape) layout(portrait) else RemoteViews(layout(landscape), layout(portrait))
    }
    manager.updateAppWidget(id, view)
}

internal fun journalWidgetLayout(context: Context, size: WidgetSize): RemoteViews {
    val layout = if (size.singleRow) R.layout.memory_widget_compact else R.layout.memory_widget
    return RemoteViews(context.packageName, layout).apply {
        val title = appText(R.string.j_journal)
        if (size.singleRow) {
            setContentDescription(R.id.widget_heading, title)
        } else {
            setTextViewText(R.id.widget_title, title)
            setViewVisibility(R.id.widget_icon, if (size == WidgetSize.SLIM) View.GONE else View.VISIBLE)
            setViewVisibility(R.id.widget_date, if (size.inlineTime) View.VISIBLE else View.GONE)
        }
        setTextViewText(R.id.widget_empty, appText(
            if (size == WidgetSize.COMPACT) R.string.widget_journal_empty_short else R.string.widget_journal_empty))
        setEmptyView(R.id.widget_list, R.id.widget_empty)
    }
}

class MemoryWidgetListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val size = WidgetSize.entries.firstOrNull { it.name == intent.data?.lastPathSegment } ?: WidgetSize.STANDARD
        return MemoryWidgetRows(applicationContext, size)
    }
}

internal data class WidgetRow(
    val id: String,
    val title: String,
    val time: String,
    val depth: Int = 0,
    val gapBefore: Boolean = false,
)

internal fun journalWidgetRows(headings: List<JournalHeading>, zone: ZoneId): List<WidgetRow> {
    val entries = journalTree(headings, emptySet())
    return entries.mapIndexed { index, item ->
        val block = item.block
        WidgetRow(
            block.id, block.title.displayJournalText().take(200), formatClock(block.at, zone),
            depth = item.depth.coerceAtMost(2),
            gapBefore = index > 0 && item.depth == 0 && (item.children > 0 || entries[index - 1].depth > 0),
        )
    }
}

private fun WidgetRow.displayTitle(size: WidgetSize, density: Float): CharSequence {
    if (depth == 0 || title.isEmpty()) return title
    val compact = size == WidgetSize.COMPACT
    val indent = if (compact) 4 + 4 * depth else 14 * depth
    val gap = ((if (compact) 3 else 6) * density).roundToInt()
    // Inherit the TextView paint so a cached bullet follows the launcher theme too.
    val bullet = BulletSpan(gap)
    val inset = (indent * density).roundToInt() - bullet.getLeadingMargin(true)
    return SpannableString(title).apply {
        setSpan(LeadingMarginSpan.Standard(inset), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(bullet, 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

internal fun journalWidgetRow(context: Context, size: WidgetSize, row: WidgetRow): RemoteViews {
    val layout = if (size.inlineTime) R.layout.memory_widget_row else R.layout.memory_widget_row_stacked
    val density = context.resources.displayMetrics.density
    val child = row.depth > 0
    val titleSize = if (size.inlineTime) 15f else 14f
    return RemoteViews(context.packageName, layout).apply {
        setTextViewText(R.id.widget_item_title, row.displayTitle(size, density))
        setTextViewTextSize(R.id.widget_item_title, TypedValue.COMPLEX_UNIT_SP, if (child) titleSize - 1 else titleSize)
        // The launcher can reapply an old RemoteViews after a theme change. Resolve
        // resource IDs in the host, including when recycling a child as a parent.
        // Android 11 uses the XML day/night colors for both levels.
        if (Build.VERSION.SDK_INT >= 31) {
            setColor(R.id.widget_item_title, "setTextColor", if (child) R.color.widget_secondary else R.color.widget_foreground)
            setColor(R.id.widget_item_date, "setTextColor", if (child) R.color.widget_secondary else R.color.widget_accent)
        }
        setInt(R.id.widget_item_title, "setMaxLines", if (size == WidgetSize.EXPANDED) 2 else 1)
        setTextViewText(R.id.widget_item_date, row.time)
        setViewVisibility(R.id.widget_item_date, if (size == WidgetSize.COMPACT) View.GONE else View.VISIBLE)
        if (!size.singleRow) {
            val inset = context.resources.getDimensionPixelSize(R.dimen.widget_column_inset)
            val padding = if (size.inlineTime) (4 * density).roundToInt() else 0
            val gap = if (row.gapBefore) (4 * density).roundToInt() else 0
            val height = context.resources.getDimensionPixelSize(R.dimen.widget_row_height)
            setViewPadding(R.id.widget_item, inset, padding + gap, inset, padding)
            setInt(R.id.widget_item, "setMinimumHeight", height + gap)
        }
        val uri = Uri.Builder().scheme("admh").authority("block").appendPath(row.id).build()
        setOnClickFillInIntent(R.id.widget_item, Intent().setData(uri))
    }
}

private class MemoryWidgetRows(private val context: Context, private val size: WidgetSize) :
    RemoteViewsService.RemoteViewsFactory {
    @Volatile private var rows = emptyList<WidgetRow>()

    override fun onCreate() = Unit
    override fun onDestroy() { rows = emptyList() }

    override fun onDataSetChanged() {
        rows = if (!AppStorage.available()) emptyList() else runCatching {
            runBlocking {
                val zone = ZoneId.systemDefault()
                val day = MemoryDay(LocalDate.now(zone), zone)
                val headings = SessionStore.readSnapshot(context) { db -> JournalStore.dayHeadings(db, day) }
                journalWidgetRows(headings, zone)
            }
        }.getOrElse { emptyList() }
    }

    override fun getCount() = rows.size
    override fun getLoadingView(): RemoteViews? = null
    override fun getViewTypeCount() = 1
    override fun hasStableIds() = false
    override fun getItemId(position: Int) = position.toLong()
    override fun getViewAt(position: Int) = rows.getOrNull(position)?.let { journalWidgetRow(context, size, it) }
}
