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
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.locusable.admh.AppLanguage
import com.locusable.admh.MainActivity
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemoryDay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.runBlocking

internal enum class WidgetList(val title: Int, val empty: Int, val action: String, val icon: Int) {
    JOURNAL(R.string.j_journal, R.string.widget_journal_empty, MainActivity.ACTION_OPEN_JOURNAL, R.drawable.ic_mic),
    PAGES(R.string.j_pages, R.string.widget_pages_empty, MainActivity.ACTION_OPEN_PAGES, R.drawable.ic_note);

    val provider: Class<out AppWidgetProvider>
        get() = when (this) {
            JOURNAL -> JournalWidget::class.java
            PAGES -> PagesWidget::class.java
        }
}

class JournalWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        updateWidgets(context, manager, ids, WidgetList.JOURNAL)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        updateWidgets(context, manager, intArrayOf(id), WidgetList.JOURNAL)
}

class PagesWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        updateWidgets(context, manager, ids, WidgetList.PAGES)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        updateWidgets(context, manager, intArrayOf(id), WidgetList.PAGES)
}

@Suppress("DEPRECATION")
internal fun refreshMemoryWidgets(context: Context, list: WidgetList) {
    val manager = AppWidgetManager.getInstance(context)
    val ids = manager.getAppWidgetIds(ComponentName(context, list.provider))
    if (ids.isEmpty()) return
    manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
}

private enum class WidgetSize(val titleLines: Int) {
    COMPACT(1), STANDARD(2), EXPANDED(3);

    companion object {
        fun forBounds(width: Int, height: Int): WidgetSize = when {
            width < 140 || height < 120 -> COMPACT
            width >= 200 && height >= 176 -> EXPANDED
            else -> STANDARD
        }
    }
}

@Suppress("DEPRECATION")
private fun updateWidgets(context: Context, manager: AppWidgetManager, ids: IntArray, list: WidgetList) {
    if (ids.isNotEmpty()) WidgetDayRefreshWorker.schedule(context)
    val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
    for (id in ids) {
        val open = Intent(context, MainActivity::class.java).setAction(list.action).addFlags(flags)
        val openList = PendingIntent.getActivity(context, id, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val item = Intent(context, MainActivity::class.java).setAction("${list.action}.ITEM").addFlags(flags)
        val openItem = PendingIntent.getActivity(context, id, item,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        fun layout(size: WidgetSize): RemoteViews {
            val adapter = Intent(context, MemoryWidgetListService::class.java)
                .setData(Uri.parse("admh-widget://list/${list.name}/$id/${size.name}"))
            val resource = if (size == WidgetSize.COMPACT) R.layout.memory_widget_compact else R.layout.memory_widget
            return RemoteViews(context.packageName, resource).apply {
                val title = appText(list.title)
                if (size != WidgetSize.COMPACT) setTextViewText(R.id.widget_title, title)
                setImageViewResource(R.id.widget_icon, list.icon)
                setContentDescription(R.id.widget_heading, title)
                setTextViewText(R.id.widget_empty, appText(list.empty))
                setEmptyView(R.id.widget_list, R.id.widget_empty)
                setRemoteAdapter(R.id.widget_list, adapter)
                setOnClickPendingIntent(R.id.widget_heading, openList)
                setOnClickPendingIntent(R.id.widget_empty, openList)
                setPendingIntentTemplate(R.id.widget_list, openItem)
            }
        }
        val view = if (Build.VERSION.SDK_INT >= 31) {
            RemoteViews(linkedMapOf(
                SizeF(110f, 54f) to layout(WidgetSize.COMPACT),
                SizeF(140f, 120f) to layout(WidgetSize.STANDARD),
                SizeF(200f, 176f) to layout(WidgetSize.EXPANDED),
            ))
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
}

class MemoryWidgetListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val list = WidgetList.entries.firstOrNull { it.name == intent.data?.pathSegments?.firstOrNull() }
        val size = WidgetSize.entries.firstOrNull { it.name == intent.data?.pathSegments?.getOrNull(2) }
            ?: WidgetSize.STANDARD
        return MemoryWidgetRows(applicationContext, list, size)
    }
}

private data class WidgetRow(val id: String, val title: String, val at: Long)

private class MemoryWidgetRows(private val context: Context, private val list: WidgetList?, private val size: WidgetSize) :
    RemoteViewsService.RemoteViewsFactory {
    @Volatile private var rows = emptyList<WidgetRow>()

    override fun onCreate() = Unit
    override fun onDestroy() { rows = emptyList() }

    override fun onDataSetChanged() {
        rows = if (!AppStorage.available()) emptyList() else runCatching {
            runBlocking {
                val zone = ZoneId.systemDefault()
                val day = MemoryDay(LocalDate.now(zone), zone)
                when (list) {
                    WidgetList.JOURNAL -> SessionStore.read(context) { db ->
                        com.locusable.admh.data.memory.JournalStore.blocks(db,day.start,day.end,limit=25)
                            .map { WidgetRow(it.id,it.title,it.at) }
                    }
                    WidgetList.PAGES -> SessionStore.read(context) { db ->
                        com.locusable.admh.data.memory.JournalStore.pages(db).take(25).map { WidgetRow(it.id,it.name,0) }
                    }
                    null -> emptyList()
                }
            }
        }.getOrElse { emptyList() }
    }

    override fun getCount() = rows.size
    override fun getLoadingView(): RemoteViews? = null
    override fun getViewTypeCount() = 1
    override fun hasStableIds() = false
    override fun getItemId(position: Int) = position.toLong()

    override fun getViewAt(position: Int): RemoteViews? {
        val row = rows.getOrNull(position) ?: return null
        val time = Instant.ofEpochMilli(row.at).atZone(ZoneId.systemDefault())
        val date = DateTimeFormatter.ofPattern("HH:mm", AppLanguage.locale()).format(time)
        val uri = Uri.Builder().scheme("admh")
            .authority(if (list == WidgetList.JOURNAL) "block" else "page").appendPath(row.id).build()
        return RemoteViews(context.packageName, R.layout.memory_widget_row).apply {
            setTextViewText(R.id.widget_item_title, row.title.take(200))
            setInt(R.id.widget_item_title, "setMaxLines", size.titleLines)
            setViewVisibility(R.id.widget_item_date, if (size == WidgetSize.COMPACT || row.at == 0L) View.GONE else View.VISIBLE)
            setTextViewText(R.id.widget_item_date, date)
            setOnClickFillInIntent(R.id.widget_item, Intent().setData(uri))
        }
    }
}
