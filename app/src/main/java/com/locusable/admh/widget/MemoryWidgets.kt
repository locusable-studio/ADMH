package com.locusable.admh.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.locusable.admh.AppLanguage
import com.locusable.admh.MainActivity
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.session.SessionStore
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.runBlocking

internal enum class WidgetList(val title: Int, val empty: Int, val action: String) {
    TOPICS(R.string.widget_topics, R.string.memory_topics_empty, MainActivity.ACTION_OPEN_MEMORY),
    RECOLLECTIONS(R.string.widget_recollections, R.string.collection_empty, MainActivity.ACTION_OPEN_NOTES);

    val provider: Class<out AppWidgetProvider>
        get() = when (this) {
            TOPICS -> TopicsWidget::class.java
            RECOLLECTIONS -> RecollectionsWidget::class.java
        }
}

class TopicsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        updateWidgets(context, manager, ids, WidgetList.TOPICS)
}

class RecollectionsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        updateWidgets(context, manager, ids, WidgetList.RECOLLECTIONS)
}

@Suppress("DEPRECATION")
internal fun refreshMemoryWidgets(context: Context, list: WidgetList) {
    val manager = AppWidgetManager.getInstance(context)
    val ids = manager.getAppWidgetIds(ComponentName(context, list.provider))
    if (ids.isEmpty()) return
    manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
}

@Suppress("DEPRECATION")
private fun updateWidgets(context: Context, manager: AppWidgetManager, ids: IntArray, list: WidgetList) {
    for (id in ids) {
        val open = Intent(context, MainActivity::class.java).setAction(list.action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val adapter = Intent(context, MemoryWidgetListService::class.java)
            .setData(Uri.parse("admh-widget://list/${list.name}/$id"))
        val view = RemoteViews(context.packageName, R.layout.memory_widget).apply {
            setTextViewText(R.id.widget_title, appText(list.title))
            setTextViewText(R.id.widget_empty, appText(list.empty))
            setEmptyView(R.id.widget_list, R.id.widget_empty)
            setRemoteAdapter(R.id.widget_list, adapter)
            setOnClickPendingIntent(R.id.widget_title, PendingIntent.getActivity(context, id, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            setOnClickPendingIntent(R.id.widget_empty, PendingIntent.getActivity(context, id, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            setPendingIntentTemplate(R.id.widget_list, PendingIntent.getActivity(context, id, Intent(open)
                .setAction("${list.action}.ITEM"), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE))
        }
        manager.updateAppWidget(id, view)
    }
}

class MemoryWidgetListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val list = WidgetList.entries.firstOrNull { it.name == intent.data?.pathSegments?.firstOrNull() }
        return MemoryWidgetRows(applicationContext, list)
    }
}

private data class WidgetRow(val id: String, val title: String, val at: Long)

private class MemoryWidgetRows(private val context: Context, private val list: WidgetList?) :
    RemoteViewsService.RemoteViewsFactory {
    @Volatile private var rows = emptyList<WidgetRow>()

    override fun onCreate() = Unit
    override fun onDestroy() { rows = emptyList() }

    override fun onDataSetChanged() {
        rows = if (!AppStorage.available()) emptyList() else runCatching {
            runBlocking {
                when (list) {
                    WidgetList.TOPICS -> SessionStore.read(context) { db ->
                        db.rawQuery("""
                            SELECT id,title,started_at FROM memory_topic
                            WHERE closed=1 AND title!='' AND summary!=''
                            ORDER BY started_at DESC,id DESC LIMIT 25
                        """.trimIndent(), null).use { cursor ->
                            buildList {
                                while (cursor.moveToNext()) add(WidgetRow(cursor.getString(0), cursor.getString(1), cursor.getLong(2)))
                            }
                        }
                    }
                    WidgetList.RECOLLECTIONS -> CardRepository.list(context).asSequence()
                        .filter { it.intakeComplete && !it.archived }
                        .sortedWith(compareByDescending<com.locusable.admh.domain.card.CardRecord> { it.createdAt }.thenByDescending { it.id })
                        .take(25)
                        .map { WidgetRow(it.id, it.title.ifBlank { it.text }, it.createdAt) }.toList()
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
        val date = DateTimeFormatter.ofPattern("MM-dd HH:mm", AppLanguage.locale()).format(time)
        val uri = Uri.Builder().scheme("admh")
            .authority(if (list == WidgetList.TOPICS) "topic" else "record").appendPath(row.id).build()
        return RemoteViews(context.packageName, R.layout.memory_widget_row).apply {
            setTextViewText(R.id.widget_item_title, row.title.take(200))
            setTextViewText(R.id.widget_item_date, date)
            setOnClickFillInIntent(R.id.widget_item, Intent().setData(uri))
        }
    }
}
