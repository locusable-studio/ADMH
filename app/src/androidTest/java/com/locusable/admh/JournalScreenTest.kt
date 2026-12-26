package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.locusable.admh.ai.AiProvider
import com.locusable.admh.ui.settings.AiProviderField
import com.locusable.admh.ui.settings.LocalModelContent
import com.locusable.admh.ui.settings.LocalModelSurface
import com.locusable.admh.ui.settings.SettingsDestination
import com.locusable.admh.ui.settings.SettingsScaffold
import com.locusable.admh.ui.settings.SettingsPageTitle
import com.locusable.admh.ui.settings.SettingsLabel
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.style.TextDecoration
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.application.memory.JournalAgent
import com.locusable.admh.application.memory.proposal
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.settings.JournalPermissions
import com.locusable.admh.data.settings.HighlightVocabulary
import com.locusable.admh.data.memory.*
import com.locusable.admh.domain.memory.DailySummary
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.ui.components.LocalCompactIme
import com.locusable.admh.ui.components.LocalHighlightVocabulary
import com.locusable.admh.ui.memory.AssistantReply
import com.locusable.admh.ui.memory.ChatMessage
import com.locusable.admh.ui.memory.ChatTaskList
import com.locusable.admh.ui.memory.JournalSummaryRow
import com.locusable.admh.ui.memory.JournalApp
import com.locusable.admh.ui.memory.JournalTasksPage
import com.locusable.admh.ui.memory.JournalChatModel
import com.locusable.admh.ui.memory.JournalItem
import com.locusable.admh.ui.memory.JournalPreviewRow
import com.locusable.admh.ui.memory.JournalRow
import com.locusable.admh.ui.memory.JournalHeader
import com.locusable.admh.ui.memory.MemoryDaySelector
import com.locusable.admh.ui.memory.formatCalendarMonth
import com.locusable.admh.ui.memory.formatSelectedDay
import com.locusable.admh.ui.memory.formatTranscriptTime
import com.locusable.admh.ui.memory.PageRow
import com.locusable.admh.ui.memory.TranscriptEntities
import com.locusable.admh.ui.memory.TranscriptRow
import com.locusable.admh.ui.theme.AdmhTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.*
import java.io.File
import java.nio.file.Files

class JournalScreenTest {
    @get:Rule val ui=createComposeRule()
    private val app=ApplicationProvider.getApplicationContext<Context>()
    private val folder=Files.createTempDirectory(app.cacheDir.toPath(),"journal-ui").toFile()
    private val permissionPrefs = "test-actions-" + folder.name
    private val locationPrefs = "test-location-" + folder.name
    private fun wrappedContext(base: Context) = object : ContextWrapper(base) {
        override fun getFilesDir() = folder
        override fun getNoBackupFilesDir() = File(folder, "private").apply { mkdirs() }
        override fun getSharedPreferences(name: String, mode: Int) =
            super.getSharedPreferences(when (name) {
                "journal-actions" -> permissionPrefs
                "recording-location" -> locationPrefs
                else -> name
            }, mode)
    }
    private val context = wrappedContext(app)
    private val model=JournalChatModel()

    @After fun close() {
        RecordingDatabase.get(context).close()
        app.deleteSharedPreferences(permissionPrefs)
        app.deleteSharedPreferences(locationPrefs)
        folder.deleteRecursively()
    }

    private fun start(settings:Boolean=false, initialId:String?=null, capture:(Boolean)->Unit={}) {
        ui.setContent {
            val activity=LocalContext.current
            val wrapped=androidx.compose.runtime.remember(activity) {
                wrappedContext(activity)
            }
            CompositionLocalProvider(LocalContext provides wrapped) {
                AdmhTheme { JournalApp(settings,false,initialId,capture, {},model) }
            }
        }
    }

    @Test fun dailySummaryIsOneCompactTargetWithAReadableFallback() {
        val excerpt = "周五发布前确认录音权限和首页布局。".repeat(10)
        val summary = androidx.compose.runtime.mutableStateOf(
            DailySummary("**本周安排**", excerpt, "仅在详情出现"))
        var opened = 0
        ui.setContent {
            AdmhTheme {
                Box(Modifier.width(280.dp)) {
                    JournalSummaryRow(summary.value) { opened++ }
                }
            }
        }
        val row = ui.onNodeWithText(appText(R.string.memory_daily_summary))
        row.assertTextContains("本周安排").assertHasClickAction()
        ui.onNodeWithText("仅在详情出现").assertDoesNotExist()
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        ui.onNodeWithText(excerpt, useUnmergedTree = true)
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(results) }
        Assert.assertEquals(2, results.single().lineCount)
        Assert.assertTrue(results.single().isLineEllipsized(1))
        row.performClick()
        ui.runOnIdle {
            Assert.assertEquals(1, opened)
            summary.value = DailySummary.parse("## 周会\n\n- **确认**排期")
        }
        row.assertTextContains("周会 确认排期").performClick()
        ui.runOnIdle { Assert.assertEquals(2, opened) }
    }

    private fun textLayout(node: SemanticsNodeInteraction): androidx.compose.ui.text.TextLayoutResult {
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    @Test fun narrowHeaderPreservesTitleAndActionsWhenTextIsEnlarged() {
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.25f)) {
                AdmhTheme {
                    Box(Modifier.width(292.dp)) { JournalHeader(R.string.j_raw, {}, {}) }
                }
            }
        }
        val title = textLayout(ui.onNodeWithText(appText(R.string.j_raw), useUnmergedTree = true))
        Assert.assertEquals(1, title.lineCount)
        Assert.assertFalse(title.hasVisualOverflow)
        ui.onNodeWithContentDescription(appText(R.string.j_search)).assertIsDisplayed().assertHasClickAction()
        ui.onNodeWithContentDescription(appText(R.string.settings)).assertIsDisplayed().assertHasClickAction()
    }

    @Test fun longPageNameKeepsItsWidthAndMovesTheCountToTheNextLine() {
        val name = "ADMH 会议纪要".repeat(5)
        ui.setContent {
            AdmhTheme { Box(Modifier.width(240.dp)) { PageRow(name, 12, "") {} } }
        }
        val title = ui.onNodeWithText(name, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val count = ui.onNodeWithText(context.resources.getQuantityString(R.plurals.j_count, 12, 12),
            useUnmergedTree = true).getUnclippedBoundsInRoot()
        Assert.assertTrue(count.top >= title.bottom)
        Assert.assertTrue(title.right - title.left > 200.dp)
    }

    private fun baseline(node: SemanticsNodeInteraction): Float {
        return node.fetchSemanticsNode().positionInRoot.y + textLayout(node).firstBaseline
    }

    @Test fun journalPreviewAlignsTimeWithTitleAndGroupsTheExcerpt() {
        val name = "项目周会讨论下个月的设计排期和产品上线安排"
        val day = java.time.LocalDate.of(2026, 12, 22)
        val date = formatSelectedDay(day, day) + " · 10:15"
        ui.setContent {
            AdmhTheme { Box(Modifier.width(360.dp)) { JournalPreviewRow(name, date, "确认排期", maxTitleLines = 3) {} } }
        }
        val title = ui.onNodeWithText(name, useUnmergedTree = true)
        val time = ui.onNodeWithText(date, useUnmergedTree = true)
        val excerpt = ui.onNodeWithText("确认排期", useUnmergedTree = true)
        val titleBounds = title.getUnclippedBoundsInRoot()
        Assert.assertTrue(textLayout(title).lineCount > 1)
        Assert.assertFalse(textLayout(title).hasVisualOverflow)
        Assert.assertTrue(titleBounds.right < time.getUnclippedBoundsInRoot().left)
        Assert.assertEquals(baseline(title), baseline(time), 1f)
        Assert.assertEquals(4f, (excerpt.getUnclippedBoundsInRoot().top - titleBounds.bottom).value, .5f)
        Assert.assertEquals(16f, textLayout(title).layoutInput.style.fontSize.value, 0f)
        Assert.assertEquals(12f, textLayout(time).layoutInput.style.fontSize.value, 0f)
    }

    @Test fun journalTimeStaysRightOfTheTitleAndTopicsFollowTheBody() {
        val block = JournalBlock("meeting", 1000L, "note", "项目周会确认下个月的设计排期和发布安排".repeat(2),
            "先做首页", null, emptySet(), false, 0)
        val category = JournalCategory("work", "工作", "", "work")
        val categories = mutableStateOf(emptyList<JournalCategory>())
        val routes = mutableListOf<String>()
        ui.setContent {
            AdmhTheme {
                Box(Modifier.fillMaxWidth().background(androidx.compose.material3.MaterialTheme.colorScheme.surface)) {
                    JournalRow(JournalItem(block, children = 12), emptyMap(), { routes.add(it) },
                        collapsed = false, onToggle = {}, categories = categories.value)
                }
            }
        }
        val time = ui.onNodeWithText(com.locusable.admh.ui.memory.formatClock(block.at), useUnmergedTree = true)
        val title = ui.onNodeWithText(block.title, useUnmergedTree = true)
        val body = ui.onNodeWithText(block.body, useUnmergedTree = true)
        val topics = ui.onNodeWithText(context.resources.getQuantityString(R.plurals.j_topics, 12, 12))
        val timeRight = time.getUnclippedBoundsInRoot().right
        Assert.assertEquals(baseline(title), baseline(time), 1f)
        Assert.assertTrue(title.getUnclippedBoundsInRoot().right < time.getUnclippedBoundsInRoot().left)
        Assert.assertTrue(topics.assertHasClickAction().getUnclippedBoundsInRoot().top >= body.getUnclippedBoundsInRoot().bottom)

        ui.runOnIdle { categories.value = listOf(category) }
        val icon = ui.onNodeWithContentDescription(category.name, useUnmergedTree = true)
        fun centerY(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().boundsInRoot.center.y
        Assert.assertEquals(centerY(time), centerY(icon), 1f)
        Assert.assertEquals(timeRight, time.getUnclippedBoundsInRoot().right)
        Assert.assertEquals(baseline(title), baseline(time), 1f)
        Assert.assertTrue(textLayout(title).lineCount > 1)
        Assert.assertFalse(textLayout(title).hasVisualOverflow)
        Assert.assertTrue(icon.getUnclippedBoundsInRoot().right < time.getUnclippedBoundsInRoot().left)

        val more = listOf(category, JournalCategory("book", "阅读", "", "book"), JournalCategory("trip", "旅行", "", "pin"))
        ui.runOnIdle { categories.value = more }
        Assert.assertEquals(timeRight, time.getUnclippedBoundsInRoot().right)
        for (item in more) {
            val symbol = ui.onNodeWithContentDescription(item.name)
            Assert.assertTrue(symbol.getUnclippedBoundsInRoot().top >= body.getUnclippedBoundsInRoot().bottom)
            symbol.performTouchInput { click() }
        }
        ui.runOnIdle { Assert.assertEquals(more.map { "block/meeting?category=" + it.id }, routes) }
    }

    @Test fun standaloneTaskCentersItsTitleNextToTheCheckbox() {
        val task = JournalBlock("task", 1000L, "todo", "确认排期", "", null, emptySet(), false, 0)
        ui.setContent {
            AdmhTheme { JournalRow(JournalItem(task), emptyMap(), {}, false, {}) }
        }
        val checkbox = ui.onNodeWithContentDescription(appText(R.string.j_task_mark, task.title), useUnmergedTree = true)
        val title = ui.onNodeWithText(task.title, useUnmergedTree = true)
        Assert.assertEquals(checkbox.fetchSemanticsNode().boundsInRoot.center.y, title.fetchSemanticsNode().boundsInRoot.center.y, 1f)
    }

    @Test fun journalEntriesAreSeparatedByWhitespaceOnly() {
        val first = JournalBlock("one", 1000L, "note", "Plan", "Morning", null, emptySet(), false, 0)
        val second = first.copy(id = "two", at = 60_000L, title = "Review", body = "")
        ui.setContent {
            AdmhTheme {
                Column(Modifier.testTag("entries").background(androidx.compose.material3.MaterialTheme.colorScheme.surface)) {
                    JournalRow(JournalItem(first), emptyMap(), {}, false, {}, belowCalendar = true)
                    JournalRow(JournalItem(second), emptyMap(), {}, false, {})
                }
            }
        }
        val entries = ui.onNodeWithTag("entries")
        val image = entries.captureToImage().asAndroidBitmap()
        val origin = entries.fetchSemanticsNode().boundsInRoot.top
        fun bounds(label: String) = ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val start = (bounds(first.body).bottom - origin).toInt() + 1
        val end = (bounds(second.title).top - origin).toInt()
        Assert.assertTrue(end > start)
        val center = image.width / 2
        val background = image.getPixel(center, start)
        for (y in start until end) Assert.assertEquals("Separator at y=$y", background, image.getPixel(center, y))
    }

    @Test fun topicCountAndArrowToggleWhileTitleAndBodyOpenDetails() {
        val routes = mutableListOf<String>()
        var toggles = 0
        val page = JournalPage("page", "ADMH", "")
        val meeting = JournalBlock("meeting", 1000L, "note", "项目讨论", "会议摘要", null, emptySet(), false, 0)
        val topic = meeting.copy(id = "topic", parent = meeting.id, title = "ADMH", body = "ADMH 进展")
        ui.setContent {
            AdmhTheme {
                Column {
                    for (item in listOf(JournalItem(meeting, children = 1), JournalItem(topic, depth = 1))) {
                        JournalRow(item, mapOf(page.id to page), { routes.add(it) }, collapsed = false, onToggle = { toggles++ })
                    }
                }
            }
        }
        for (text in listOf(meeting.title, meeting.body, topic.title, topic.body)) {
            ui.onNodeWithText(text, useUnmergedTree = true).performTouchInput { click() }
        }
        ui.runOnIdle {
            Assert.assertEquals(listOf("block/meeting", "block/meeting", "block/topic", "block/topic"), routes)
            Assert.assertEquals(0, toggles)
        }
        val arrows = ui.onAllNodesWithContentDescription(appText(R.string.j_open))
        ui.onNodeWithText(context.resources.getQuantityString(R.plurals.j_topics, 1, 1), useUnmergedTree = true)
            .performTouchInput { click() }
        arrows[0].performTouchInput { click(centerRight - Offset(8f, 0f)) }
        arrows[1].performTouchInput { click() }
        ui.runOnIdle {
            Assert.assertEquals(3, toggles)
            Assert.assertEquals(4, routes.size)
        }
    }

    @Test fun journalEntityLinksHandleAliasesMissingNamesAndClippedBodyWithoutOpeningTheRow() {
        val routes = mutableListOf<String>()
        val pages = listOf(JournalPage("person", "康明", "", aliases = listOf("小康")),
            JournalPage("project", "ADMH", ""), JournalPage("place", "杭州", "")).associateBy { it.id }
        val meeting = JournalBlock("meeting", 1000L, "note", "小康讨论计划", "第一行\n第二行\n第三行\nADMH",
            null, pages.keys, false, 0)
        val topic = meeting.copy(id = "topic", parent = meeting.id, title = "细节", body = "康明确认进度", pages = setOf("person"))
        ui.setContent {
            AdmhTheme {
                Column {
                    for (item in listOf(JournalItem(meeting, children = 1), JournalItem(topic, depth = 1))) {
                        JournalRow(item, pages, { routes.add(it) }, collapsed = false, onToggle = { routes.add("toggle") })
                    }
                }
            }
        }
        fun tapText(text: String, offset: Int) {
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            val node = ui.onNodeWithText(text, useUnmergedTree = true)
            node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(results) }
            val target = results.single().getBoundingBox(offset).center
            node.performTouchInput { click(target) }
        }
        tapText("康明讨论计划", 0)
        tapText("康明讨论计划", 5)
        ui.onNodeWithText("杭州").performTouchInput { click() }
        ui.onNodeWithText("ADMH").performTouchInput { click() }
        tapText(topic.body, 0)
        tapText(topic.body, 5)
        ui.onNodeWithText("康明").assertDoesNotExist()
        ui.runOnIdle {
            Assert.assertEquals(listOf("page/person", "block/meeting", "page/place", "page/project",
                "page/person", "block/topic"), routes)
        }
    }

    @Test fun entityLinksStayUnderlinedBesideHighlightsAndOnCompletedTasks() {
        val pages = mapOf("person" to JournalPage("person", "康明", ""))
        val entry = JournalBlock("trip", 1000L, "note", "联系康明", "请康明核对预算", null, pages.keys, false, 0)
        val task = entry.copy(id = "task", kind = "todo", title = "通知康明", body = "", done = true)
        ui.setContent { AdmhTheme {
            CompositionLocalProvider(LocalHighlightVocabulary provides mapOf("预算" to "BLUE", "康明" to "RED")) {
                Column {
                    for (row in listOf(entry, task)) {
                        JournalRow(JournalItem(row), pages, {}, collapsed = false, onToggle = {})
                    }
                }
            }
        } }
        for (text in listOf(entry.title, entry.body, task.title)) {
            val rendered = textLayout(ui.onNodeWithText(text, useUnmergedTree = true)).layoutInput.text
            val link = rendered.getLinkAnnotations(0, rendered.length).single()
            Assert.assertEquals("康明", text.substring(link.start, link.end))
            val expected = if (text == task.title) TextDecoration.Underline + TextDecoration.LineThrough else TextDecoration.Underline
            Assert.assertEquals(expected, link.item.styles?.style?.textDecoration)
            if (text == entry.body) {
                val highlight = rendered.spanStyles.single { it.start == text.indexOf("预算") }.item
                Assert.assertNull(highlight.textDecoration)
            }
        }
    }

    @Test fun journalEntityTouchesStayOnTheLinkedWords() {
        val routes = mutableListOf<String>()
        val pages = listOf(JournalPage("person", "康明", ""), JournalPage("place", "杭州", "")).associateBy { it.id }
        val entry = JournalBlock("trip", 1000L, "note", "联系康明", "请康明去杭州\n今天出发",
            null, pages.keys, false, 0)
        ui.setContent { AdmhTheme {
            JournalRow(JournalItem(entry), pages, { routes.add(it) }, collapsed = false, onToggle = {})
        } }
        val title = ui.onNodeWithText(entry.title, useUnmergedTree = true)
        val last = textLayout(title).getBoundingBox(entry.title.lastIndex)
        title.performTouchInput { click(last.centerRight + Offset(last.width / 4, 0f)) }
        val body = ui.onNodeWithText(entry.body, useUnmergedTree = true)
        val layout = textLayout(body)
        for (offset in 0..5) {
            body.performTouchInput { click(layout.getBoundingBox(offset).center) }
        }
        val below = layout.getBoundingBox(entry.body.indexOf('天'))
        body.performTouchInput { click(below.topCenter + Offset(0f, below.height / 4)) }
        ui.runOnIdle {
            Assert.assertEquals(listOf("block/trip", "block/trip", "page/person", "page/person",
                "block/trip", "page/place", "page/place", "block/trip"), routes)
        }
    }

    @Test fun homeShowsSeparateLinkCountsAndFoldedTopicOpensItsOwnDetails() {
        val db = RecordingDatabase.get(context).writableDatabase
        val now = System.currentTimeMillis()
        val root = JournalStore.put(db, null, now, EntryDraft("产品周会"), null)
        val topic = JournalStore.put(db, null, now, EntryDraft("日历调整", "统一周历和月历"), root)
        val before = JournalStore.put(db, null, now - 172800000L, EntryDraft("讨论原型"), null)
        val after = JournalStore.put(db, null, now + 172800000L, EntryDraft("新版上线"), null)
        for ((source, target) in listOf(root to before, topic to before, after to topic)) {
            db.execSQL("INSERT INTO block_reference(source,target) VALUES(?,?)", arrayOf(source, target))
        }
        start()
        val earlier = appText(R.string.j_earlier_count, 1)
        val both = earlier + " · " + appText(R.string.j_later_count, 1)
        waitFor(earlier).assertTextContains("产品周会")
        waitFor(both).assertTextContains("日历调整")
        ui.onAllNodesWithContentDescription(appText(R.string.j_open))[1].performClick()
        ui.onNodeWithText("统一周历和月历").assertDoesNotExist()
        ui.onNodeWithText(both, useUnmergedTree = true).assertIsDisplayed().performTouchInput { click() }
        waitFor(appText(R.string.j_detail))
        waitFor("统一周历和月历").assertIsDisplayed()
        waitFor("讨论原型").assertHasClickAction()
        waitFor("新版上线").assertHasClickAction()
    }

    @Test fun referencesAtTheSameInstantHaveNoEarlierOrLaterLabel() {
        val db = RecordingDatabase.get(context).writableDatabase
        val at = System.currentTimeMillis()
        val current = JournalStore.put(db, null, at, EntryDraft("项目周会"), null)
        val other = JournalStore.put(db, null, at, EntryDraft("确认发布日期"), null)
        db.execSQL("INSERT INTO block_reference(source,target) VALUES(?,?)", arrayOf(other,current))
        start(initialId = current)
        waitFor(appText(R.string.j_concurrent)).assertIsDisplayed()
        ui.onNodeWithText(appText(R.string.j_refs)).assertDoesNotExist()
        ui.onNodeWithText(appText(R.string.j_backlinks)).assertDoesNotExist()
        waitFor("确认发布日期").assertHasClickAction().performClick()
        waitFor("项目周会").assertHasClickAction()
        waitFor(appText(R.string.j_concurrent)).assertIsDisplayed()
    }

    @Test fun linkedEntriesShowDatesAndTimesInChronologicalOrder() {
        val today = java.time.LocalDate.now()
        fun date(day: Int) = java.time.LocalDate.of(today.year,12,day)
        val discussion = "讨论把日记设为首页"
        val trial = "试用日记首页原型"
        val decision = "确定日记为默认首页"
        val change = "完成首页切换和日期导航"
        val release = "日记首页随新版上线"
        val current = runBlocking {
            val project = fixturePage(context,"ADMH","全天记忆助手")
            suspend fun entry(day: Int, time: String, title: String, body: String = ""): String {
                val at = date(day).atTime(java.time.LocalTime.parse(time)).atZone(java.time.ZoneId.systemDefault())
                    .toInstant().toEpochMilli()
                val sources = if (body.isEmpty()) emptySet() else {
                    val row = MemorySegment("sample-$day","demo",at,at+8000,body)
                    MemoryStore.save(context,row)
                    setOf(row.id)
                }
                return JournalStore.saveBlock(context,null,at,EntryDraft(title,body,pages=setOf(project),sources=sources),null)
            }
            val a = entry(14,"10:15",discussion,"林檎提议打开应用就能看到今天发生的事。先试一版原型，再决定是否调整首页。")
            val b = entry(15,"15:40",trial)
            val c = entry(16,"14:30",decision,"团队决定打开 ADMH 时直接展示当天日记。顶部可以切换日期，原文、页面和对话保留在底部导航。")
            val d = entry(17,"17:05",change)
            val e = entry(18,"09:20",release,"新版已发布，打开应用就能看到当天的日记。旧版用户升级后也会进入新首页。")
            val db = RecordingDatabase.get(context).writableDatabase
            BlockLinks.commit(context,BlockLinks.next(db)!!,setOf(BlockLink(e,c),BlockLink(c,b),BlockLink(d,c),BlockLink(c,a)))
            c
        }
        start(initialId=current)
        fun checkRow(title: String, day: Int, time: String) = waitFor(title).assertHasClickAction()
            .assertTextContains(formatSelectedDay(date(day),today) + " · " + time).getUnclippedBoundsInRoot().top
        val earlier = waitFor(appText(R.string.j_refs)).getUnclippedBoundsInRoot().top
        val later = waitFor(appText(R.string.j_backlinks)).getUnclippedBoundsInRoot().top
        val positions = listOf(earlier,checkRow(discussion,14,"10:15"),checkRow(trial,15,"15:40"),
            later,checkRow(change,17,"17:05"),checkRow(release,18,"09:20"))
        Assert.assertTrue(positions.zipWithNext().all { (a,b) -> a < b })
        snap("decision")
        waitFor(discussion).performClick()
        waitFor(appText(R.string.j_backlinks)).assertIsDisplayed()
        snap("earlier")
        waitFor(decision).performClick()
        waitFor(release).performClick()
        waitFor(appText(R.string.j_refs)).assertIsDisplayed()
        snap("later")
    }

    @Test fun detailShowsNestedTopicsAndFoldsOnlyTheSelectedBranch() {
        captureScreens = false
        val now = System.currentTimeMillis()
        runBlocking {
            val root = JournalStore.saveBlock(context, null, now, EntryDraft("产品周会", "确认本周计划"), null)
            val topic = JournalStore.saveBlock(context, null, now, EntryDraft("日历调整", "统一周历和月历"), root)
            JournalStore.saveBlock(context, null, now, EntryDraft("翻月标题"), topic)
            JournalStore.saveBlock(context, null, now, EntryDraft("搜索预览"), root)
        }
        start()
        waitFor("产品周会").performClick()
        waitFor(appText(R.string.j_detail))
        waitFor("翻月标题").assertIsDisplayed()
        val arrows = ui.onAllNodesWithContentDescription(appText(R.string.j_open))
        arrows[1].performClick()
        ui.onNodeWithText("翻月标题").assertDoesNotExist()
        waitFor("搜索预览").assertIsDisplayed()
        arrows[1].performClick()
        waitFor("翻月标题").assertIsDisplayed()
        arrows[0].performClick()
        waitFor("确认本周计划").assertIsDisplayed()
        ui.onNodeWithText("日历调整").assertDoesNotExist()
        ui.onNodeWithText("搜索预览").assertDoesNotExist()
        arrows[0].performClick()
        waitFor("日历调整").performClick()
        waitFor("统一周历和月历").assertIsDisplayed()
        ui.onNodeWithText("确认本周计划").assertDoesNotExist()
        ui.onNodeWithText("搜索预览").assertDoesNotExist()
        ui.onNodeWithText(appText(R.string.j_raw)).assertDoesNotExist()
        waitFor("产品周会").assertHasClickAction().performClick()
        waitFor("搜索预览").assertIsDisplayed()
        waitFor("确认本周计划").assertIsDisplayed()
    }

    @Test fun recordingControlStaysOnTopLevelWhenOpeningDetails() {
        val state = com.locusable.admh.capture.AmbientRecorder.mutableState
        val original = state.value
        val title = "会议记录"
        runBlocking { JournalStore.saveBlock(context, null, System.currentTimeMillis(), EntryDraft(title), null) }
        try {
            state.value = original.copy(phase = com.locusable.admh.capture.CapturePhase.Recording)
            start { error("Opening details must not change recording") }
            waitFor(appText(R.string.j_recording)).assertIsDisplayed()
            snap("journal-recording")
            waitFor(title).performClick()
            waitFor(appText(R.string.j_detail)).assertIsDisplayed()
            ui.onNodeWithText(appText(R.string.j_recording)).assertDoesNotExist()
            ui.onNodeWithContentDescription(appText(R.string.j_stop_record)).assertDoesNotExist()
            back()
            waitFor(appText(R.string.j_recording)).assertIsDisplayed()
        } finally {
            state.value = original
        }
    }

    @Test fun homeRecordingControlTogglesInPlace() {
        val state = com.locusable.admh.capture.AmbientRecorder.mutableState
        val original = state.value
        val actions = mutableListOf<Boolean>()
        try {
            state.value = com.locusable.admh.capture.CaptureState()
            start { actions.add(it) }
            tap(R.string.j_paused)
            ui.runOnIdle { state.value = original.copy(phase=com.locusable.admh.capture.CapturePhase.Starting) }
            waitFor(appText(R.string.j_starting)).assertIsNotEnabled()
            ui.runOnIdle { state.value = original.copy(phase=com.locusable.admh.capture.CapturePhase.Recording) }
            tap(R.string.j_recording)
            ui.runOnIdle { state.value = original.copy(phase=com.locusable.admh.capture.CapturePhase.Stopping) }
            waitFor(appText(R.string.j_stopping)).assertIsNotEnabled()
            ui.onNodeWithContentDescription(appText(R.string.j_search)).assertIsDisplayed()
            Assert.assertEquals(listOf(true,false),actions)
        } finally {
            state.value = original
        }
    }

    private fun waitFor(text:String):SemanticsNodeInteraction {
        val rows=ui.onAllNodesWithText(text)
        try { ui.waitUntil(6000) { rows.fetchSemanticsNodes().isNotEmpty() } }
        catch(e:ComposeTimeoutException) { throw AssertionError("Missing $text "+ui.onRoot().printToString().take(2500),e) }
        return rows.onFirst()
    }
    private fun tap(label:Int) = waitFor(appText(label)).performClick()
    private fun nav(label: Int) = ui.onNode(hasText(appText(label)) and
        SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and hasClickAction())
    private fun icon(label:Int) = ui.onNodeWithContentDescription(appText(label)).performClick()
    private fun back() = icon(R.string.back)
    private var captureScreens=true
    private fun snap(name:String,dialog:Boolean=false) {
        if(!captureScreens) return
        ui.waitForIdle()
        if (InstrumentationRegistry.getArguments().getString("screens")!="yes") return
        if (ui.onAllNodes(hasSetTextAction() and isFocused()).fetchSemanticsNodes().isNotEmpty()) {
            androidx.test.espresso.Espresso.closeSoftKeyboard()
        }
        android.os.SystemClock.sleep(520)
        ui.mainClock.advanceTimeBy(400)
        ui.waitForIdle()
        val image = if (dialog) {
            ui.onNode(isDialog() or isPopup()).assertIsDisplayed()
            checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        } else ui.onRoot().captureToImage().asAndroidBitmap()
        val target=File(app.cacheDir,"screens").apply { mkdirs() }
        File(target,"$name.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
    }

    @Test fun modelCardsKeepTheirBoundsOnEveryTransition() {
        val state = mutableIntStateOf(0)
        val models = listOf(
            Triple(SettingsDestination.SPEECH_MODEL, "SenseVoice Small", 239549735L),
            Triple(SettingsDestination.SPEAKER_MODEL, "CAMPPlus · Pyannote", 34274077L),
            Triple(SettingsDestination.EMBEDDING_MODEL, "MiniLM", 123377177L),
        )
        ui.setContent { AdmhTheme {
            SettingsScaffold(onBack = {}) { padding ->
                Column(Modifier.fillMaxSize().padding(padding)) {
                    SettingsPageTitle(appText(R.string.j_download))
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        SettingsLabel(appText(R.string.j_devices), Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            models.forEach { (type, name, size) ->
                                Box(Modifier.testTag(type.name)) {
                                    LocalModelSurface {
                                        LocalModelContent(type, name, size, ready = state.intValue == 4,
                                            progress = if (state.intValue == 1) size / 3 else null,
                                            verifying = state.intValue == 2,
                                            error = if (state.intValue == 3) appText(R.string.model_download_http_error, 503) else null,
                                            onDownload = { state.intValue = 1 }, onCancel = { state.intValue = 0 })
                                    }
                                }
                            }
                        }
                    }
                    com.locusable.admh.ui.components.AppPrimaryButton(appText(R.string.next), enabled = state.intValue == 4) {}
                }
            }
        } }
        fun bounds() = models.map { ui.onNodeWithTag(it.first.name).getUnclippedBoundsInRoot() } +
            ui.onNodeWithText(appText(R.string.next)).getUnclippedBoundsInRoot()
        val initial = bounds()
        snap("cards-idle")
        tap(R.string.download_model)
        waitFor(appText(R.string.cancel))
        Assert.assertEquals(initial, bounds())
        snap("cards-progress")
        tap(R.string.cancel)
        waitFor(appText(R.string.download_model))
        Assert.assertEquals(initial, bounds())
        for ((index, label) in listOf(2 to "verify", 3 to "error", 4 to "ready")) {
            ui.runOnIdle { state.intValue = index }
            Assert.assertEquals(label, initial, bounds())
            ui.onNodeWithText(appText(R.string.update_check)).assertDoesNotExist()
            snap("cards-" + label)
            if (index == 3) {
                ui.onAllNodesWithText(appText(R.string.model_download_http_error, 503)).assertCountEquals(3)
                ui.onAllNodesWithText(appText(R.string.model_download_http_error, 503)).onFirst().performClick()
                waitFor(appText(R.string.j_model_error)).assertIsDisplayed()
                tap(R.string.close_capsules)
                Assert.assertEquals(initial, bounds())
                tap(R.string.redownload)
                waitFor(appText(R.string.cancel))
                Assert.assertEquals(initial, bounds())
            }
        }
    }

    private fun assertPermissionGroups() {
        val required = listOf(R.string.microphone, R.string.storage_access_title, R.string.battery_optimization_permission)
        val optional = listOf(R.string.notification_permission, R.string.location_permission)
        ui.onAllNodes(isToggleable()).assertCountEquals(required.size + optional.size)
        val sequence = listOf(R.string.j_required) + required + R.string.permission_optional + optional
        val bounds = sequence.map { label ->
            val node = ui.onNodeWithText(appText(label))
            if (label in required || label in optional) node.assert(isToggleable()).assertHasClickAction()
            else node.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            node.getUnclippedBoundsInRoot()
        }
        bounds.zipWithNext().forEach { (first, second) -> Assert.assertTrue(first.bottom <= second.top) }
        Assert.assertEquals(bounds.first().left, bounds[required.size + 1].left)
        ui.onNodeWithText(appText(R.string.j_record_location)).assertDoesNotExist()
        ui.onNodeWithText(appText(R.string.j_clear_places)).assertDoesNotExist()
    }

    @Test fun setupScreens() {
        val page=androidx.compose.runtime.mutableIntStateOf(0)
        var done=false
        ui.setContent {
            val activity = LocalContext.current
            val wrapped = androidx.compose.runtime.remember(activity) { wrappedContext(activity) }
            CompositionLocalProvider(LocalContext provides wrapped) {
                AdmhTheme {
                    com.locusable.admh.ui.settings.SetupPage(page.intValue,true,{ page.intValue=it }) { done=true }
                }
            }
        }
        ui.onNodeWithContentDescription(appText(R.string.back)).assertDoesNotExist()
        snap("welcome")
        val button = ui.onNodeWithText(appText(R.string.j_start)).getUnclippedBoundsInRoot()
        tap(R.string.j_start)
        waitFor(appText(R.string.notification_permission))
        Assert.assertEquals(button.bottom, ui.onNodeWithText(appText(R.string.next)).getUnclippedBoundsInRoot().bottom)
        back()
        waitFor(appText(R.string.j_start)).performClick()
        waitFor(appText(R.string.notification_permission))
        assertPermissionGroups()
        ui.onNodeWithText(appText(R.string.next)).assertIsEnabled()
        snap("setup-permissions")
        tap(R.string.next)
        waitFor("SenseVoice Small")
        snap("setup-models")
        ui.onNodeWithText(appText(R.string.next)).assertIsNotEnabled()
        ui.runOnIdle { page.intValue=3 }
        waitFor(appText(R.string.finish_setup))
        snap("setup-ai")
        ui.onNodeWithText(appText(R.string.model_config_failed)).assertDoesNotExist()
        tap(R.string.finish_setup)
        ui.runOnIdle { Assert.assertTrue(done) }
    }

    private fun proposeEdit(title: String) {
        val old = JournalBlock("existing", 1000, "note", "原记录", "", null, emptySet(), false, 0)
        runBlocking {
            model.handleAnswer(context,JournalAgent.Answer("修改标题",emptyList(),
                confirmation=JournalChange(old,title).proposal(),appliedText="标题已改成$title。"))
        }
    }

    @Test fun chatPreviewsTitleAndBodyEditsSeparately() {
        val id = runBlocking {
            JournalStore.message(context,true,"把周会标题里的「飞书文档」改成「飞书表格」，正文的「小林」改成「小琳」。")
            JournalStore.saveBlock(context,null,1000,EntryDraft("周会 · 飞书文档排期","小林周三确认排期。"),null)
        }
        fun current() = JournalStore.blocks(RecordingDatabase.get(context).readableDatabase,id=id).single()
        val original = current()
        val edit = JournalChange.replace(original,listOf(
            JournalReplacement("title","飞书文档","飞书表格"),
            JournalReplacement("body","小林","小琳")))
        val answer = JournalAgent.Answer("找到这条周会记录，两处修改如下。",emptyList(),confirmation=edit.proposal(),
            appliedText = "周会标题改成了飞书表格排期，正文中的姓名也改成了小琳。")
        runBlocking { model.handleAnswer(context,answer) }
        start()
        tap(R.string.j_chat)
        waitFor(answer.text)
        waitFor(appText(R.string.j_replace_title)).assertIsDisplayed()
        waitFor("飞书文档 → 飞书表格").assertIsDisplayed()
        waitFor(appText(R.string.j_replace_body)).assertIsDisplayed()
        waitFor("小林 → 小琳").assertIsDisplayed()
        snap("journal-text-edit")
        tap(R.string.cancel)
        ui.waitForIdle()
        Assert.assertEquals(original,current())
        runBlocking { model.handleAnswer(context,answer) }
        val before = JournalStore.messages(RecordingDatabase.get(context).readableDatabase)
        ui.runOnIdle { model.save(context) }
        ui.waitUntil(5000) { !model.busy }
        Assert.assertNull(model.error)
        val after = JournalStore.messages(RecordingDatabase.get(context).readableDatabase)
        Assert.assertEquals(before.map { it.id }, after.map { it.id })
        Assert.assertEquals(before.drop(1), after.drop(1))
        Assert.assertEquals(answer.appliedText, after.first().text)
        waitFor(requireNotNull(answer.appliedText))
        Assert.assertTrue(after.first().steps.any { it.contains("飞书文档 → 飞书表格") })
        Assert.assertEquals("周会 · 飞书表格排期",current().title)
        Assert.assertEquals("小琳周三确认排期。",current().body)
    }

    @Test fun swipeDownDismissesConfirmationWithoutSaving() {
        start()
        tap(R.string.j_chat)
        waitFor(appText(R.string.j_guide))
        proposeEdit("下滑取消这条记录")
        val title = waitFor(appText(R.string.j_edit_confirm))
        title.assertIsDisplayed().performTouchInput {
            swipe(center, center + androidx.compose.ui.geometry.Offset(0f, 500f), durationMillis = 180)
        }
        ui.waitUntil(3000) { ui.onAllNodesWithText("下滑取消这条记录").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithContentDescription(appText(R.string.j_send)).assertIsDisplayed()
        Assert.assertTrue(JournalStore.blocks(RecordingDatabase.get(context).readableDatabase).isEmpty())
    }

    @Test fun updatePreview() {
        val version="2026.12.16"
        val uri=java.net.URI("https://github.com/locusable-studio/ADMH/releases/download/v$version/ADMH-$version.apk")
        val update=com.locusable.admh.update.ReleaseUpdate(2000,version,"日记支持层级展开，可从页面查看跨天记录。",uri,1,"f".repeat(64))
        ui.setContent { AdmhTheme {
            com.locusable.admh.ui.settings.AppUpdateDialog(
                com.locusable.admh.update.UpdateStatus.Available(update,false),{},{},{})
        } }
        waitFor(appText(R.string.update_available))
        snap("update",true)
    }

    @Test fun transcriptsAndEntitiesHaveNoIndependentEntry() {
        start()
        waitFor(appText(R.string.j_noentries))
        ui.onNodeWithText(appText(R.string.j_raw)).assertDoesNotExist()
        ui.onNodeWithText(appText(R.string.j_pages)).assertDoesNotExist()
        nav(R.string.j_journal).assertIsSelected()
        nav(R.string.j_todo).assertIsDisplayed()
        nav(R.string.cat_title).assertIsDisplayed()
        nav(R.string.j_chat).assertIsDisplayed()
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        icon(R.string.j_search)
        val field = ui.onNode(hasSetTextAction())
        field.assertIsDisplayed().performTextInput("周会")
        field.performImeAction()
        waitFor(appText(R.string.no_results))
        icon(R.string.j_close_search)
        field.assertIsDisplayed().assertTextContains("")
        icon(R.string.back)
        waitFor(appText(R.string.j_noentries))
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test fun emptyTabs() {
        start()
        waitFor(appText(R.string.j_noentries)).assertIsDisplayed()
        snap("empty-journal")
        nav(R.string.j_todo).performClick()
        waitFor(appText(R.string.j_task_empty)).assertIsDisplayed()
        nav(R.string.cat_title).performClick()
        waitFor(appText(R.string.cat_none_yet)).assertIsDisplayed()
        snap("empty-categories")
        tap(R.string.j_chat)
        waitFor(appText(R.string.j_guide)).assertIsDisplayed()
        snap("empty-chat")
        ui.onNode(hasSetTextAction()).assertIsEnabled()
    }

    @Test fun taskDetailsShowOnlyTheirOwnEvidenceAndReturnToFilteredTasks() {
        val today = java.time.LocalDate.now()
        val zone = java.time.ZoneId.systemDefault()
        fun at(h: Int, m: Int, ago: Long = 0) =
            today.minusDays(ago).atTime(h, m).atZone(zone).toInstant().toEpochMilli()
        val title = "把新版日记原型发给林澈"
        val poster = "去印刷店取海报"
        val original = "明天下班去印刷店取一下海报，记得带取件码。"
        val rawTime = at(15, 20, 1)
        runBlocking {
            MemoryStore.saveSegments(context, listOf(
                MemorySegment("poster", "studio", rawTime, rawTime + 1000, original),
                MemorySegment("hike", "trip", at(10, 15), at(10, 16), "周日徒步，先问游客中心。"),
                MemorySegment("other", "studio", rawTime - 3000, rawTime - 1000, "选了蓝色的海报。")))
            JournalStore.write(context) {
                fun event(at: Long, name: String, body: String, sources: Set<String> = emptySet()) =
                    JournalStore.put(this, null, at, EntryDraft(name, body, sources = sources), null)
                fun todo(at: Long, title: String, parent: String? = null, body: String = "", sources: Set<String> = emptySet()) =
                    JournalStore.put(this, null, at, EntryDraft(title, body, "todo", sources = sources), parent)
                val meeting = event(at(16, 10), "ADMH 首页评审", "和林澈确认了日记首页的布局，先试用一周。")
                todo(at(16, 15), title, meeting)
                val film = event(at(12, 0), "周六的放映会", "场地已经订好，周六下午三点进场布置。")
                todo(at(12, 10), "带投影仪和转接头", film)
                todo(at(10, 15), "确认北门步道是否开放", sources = setOf("hike"))
                val recording = event(at(17, 0, 1), "录音稳定性测试", "在两台手机上测试。")
                todo(at(17, 8, 1), "复现锁屏后录音中断的问题", recording)
                val print = event(rawTime - 3000, "放映会海报定稿", "海报已送印。", setOf("other"))
                todo(rawTime, poster, print, sources = setOf("poster"))
                todo(at(9, 0, 2), "向客服要新套餐报价", body = "对比两档套餐的月费。")
                val done = todo(at(8, 0, 2), "预约会议室")
                execSQL("UPDATE block SET done=1 WHERE record_key=?", arrayOf(done))
            }
        }
        start()
        snap("tasks-journal")
        nav(R.string.j_todo).performClick()
        waitFor(appText(R.string.j_task_open) + "  6").assertIsSelected()
        waitFor(title).assertTextContains("ADMH 首页评审").assertTextContains("16:15")
        waitFor("确认北门步道是否开放").assertTextContains("10:15").assertTextContains("周日徒步，先问游客中心。")
        val taskTitle = ui.onNodeWithText(title, useUnmergedTree = true)
        val taskTime = ui.onNodeWithText("16:15", useUnmergedTree = true)
        Assert.assertEquals(baseline(taskTitle), baseline(taskTime), 1f)
        Assert.assertTrue(taskTitle.getUnclippedBoundsInRoot().right < taskTime.getUnclippedBoundsInRoot().left)
        waitFor(appText(R.string.j_task_yesterday, formatSelectedDay(today.minusDays(1), today))).assertIsDisplayed()
        ui.onNodeWithText("预约会议室").assertDoesNotExist()
        snap("tasks-open")
        fun mark() = ui.onNodeWithContentDescription(appText(R.string.j_task_mark, title)).performClick()
        mark()
        waitFor(appText(R.string.j_task_open) + "  5")
        ui.onNodeWithText(title).assertDoesNotExist()
        tap(R.string.j_task_undo)
        waitFor(title).assertIsDisplayed()
        mark()
        waitFor(appText(R.string.j_completed) + "  2").performClick()
        waitFor("预约会议室")
        ui.onNodeWithContentDescription(appText(R.string.j_task_reopen, title)).performClick()
        waitFor(appText(R.string.j_task_open) + "  6").performClick()
        waitFor(title)
        icon(R.string.j_task_search)
        val search = ui.onNode(hasSetTextAction())
        search.performTextInput("游客中心")
        waitFor(appText(R.string.j_task_open) + "  1")
        waitFor("确认北门步道是否开放")
        search.performTextReplacement("无匹配的待办")
        waitFor(appText(R.string.no_results))
        icon(R.string.j_close_search)
        waitFor(title)
        search.performTextInput("放映会")
        search.performImeAction()
        waitFor(appText(R.string.j_task_open) + "  2")
        ui.onNodeWithText(title).assertDoesNotExist()
        waitFor("带投影仪和转接头")
        waitFor(poster).assertTextContains("放映会海报定稿").performClick()
        waitFor(appText(R.string.j_todo)).assertIsDisplayed()
        ui.onNodeWithText(appText(R.string.j_detail)).assertDoesNotExist()
        snap("tasks-detail")
        tap(R.string.j_raw)
        waitFor(original).assertIsDisplayed()
        ui.onNodeWithText("选了蓝色的海报。").assertDoesNotExist()
        back()
        waitFor(appText(R.string.j_raw)).assertIsDisplayed()
        back()
        waitFor(appText(R.string.j_task_open) + "  2").assertIsSelected()
        search.assertTextContains("放映会")
        waitFor(poster).performClick()
        waitFor(appText(R.string.j_raw)).assertIsDisplayed()
        ui.onNodeWithContentDescription(appText(R.string.j_task_mark,poster)).performClick()
        waitFor(appText(R.string.j_task_undo))
        back()
        waitFor(appText(R.string.j_task_open) + "  1")
        icon(R.string.j_task_close_search)
        waitFor(appText(R.string.j_task_open) + "  5")
        ui.onNodeWithText(poster).assertDoesNotExist()
        waitFor("复现锁屏后录音中断的问题").assertTextContains("录音稳定性测试")
        nav(R.string.j_journal).performClick()
        waitFor(formatSelectedDay(today, today)).assertIsDisplayed()
    }

    @Test fun taskDetailsPreservePaginationAndCollapsedJournalEventsOnBack() {
        val time = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val last = "最早的待办"
        runBlocking {
            JournalStore.write(context) {
                val parent = JournalStore.put(this, null, time, EntryDraft("项目讨论"), null)
                JournalStore.put(this, null, time + 1, EntryDraft(last, kind = "todo"), parent)
                repeat(85) {
                    JournalStore.put(this, null, time + 1000 + it, EntryDraft("任务 $it", kind = "todo"), null)
                }
            }
        }
        start()
        waitFor("任务 84")
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(86)
        waitFor(last)
        icon(R.string.j_open)
        ui.onNodeWithText(last).assertDoesNotExist()
        list.performScrollToIndex(0)
        nav(R.string.j_todo).performClick()
        waitFor("任务 84")
        list.performScrollToIndex(80)
        waitFor("任务 5")
        list.performScrollToNode(hasText(last))
        waitFor(last).performClick()
        waitFor("项目讨论").assertIsDisplayed()
        back()
        waitFor(appText(R.string.j_task_open) + "  86")
        waitFor(last).assertIsDisplayed()
        nav(R.string.j_journal).performClick()
        waitFor("任务 84").assertIsDisplayed()
        list.performScrollToIndex(85)
        waitFor("项目讨论").assertIsDisplayed()
        ui.onNodeWithText(last).assertDoesNotExist()
    }

    private fun categoryButton(): SemanticsNodeInteraction = nav(R.string.cat_title)

    @Test fun prototypeWalkthrough() {
        val today=java.time.LocalDate.now()
        val zone=java.time.ZoneId.systemDefault()
        val day=com.locusable.admh.domain.memory.MemoryDay(today,zone)
        fun at(h:Int,m:Int,ago:Long=0)=today.minusDays(ago).atTime(h,m).atZone(zone).toInstant().toEpochMilli()
        val meeting="和 林澈 讨论 ADMH 的日记设计"
        val notes="参考 Logseq 的双向链接，同一条记录可以出现在多个页面。"
        val lunch="和 林澈 在巷口吃午饭"
        val passport="把 护照 放进了 书房 第二个抽屉"
        val weight="晚间体重 65.2 kg"
        val task="发送日记原型"
        val summary="和林澈确定了 ADMH 日记的布局，周五发原型。护照收在书房的第二个抽屉。"
        runBlocking {
            val room=fixturePage(context,"书房","家中物品的收纳位置。")
            val document=fixturePage(context,"护照","证件存放与使用记录。")
            val logseq=fixturePage(context,"Logseq","双向链接、日记与块引用的设计参考。")
            val person=fixturePage(context,"林澈","一起做 ADMH 的设计师。")
            val project=fixturePage(context,"ADMH","全天记录与个人记忆应用的产品设计和开发。")
            val self=com.locusable.admh.speaker.SpeakerStore.SELF_ID
            val version=com.locusable.admh.speaker.SpeakerModelStore.VERSION
            RecordingDatabase.get(context).writableDatabase.execSQL(
                "INSERT INTO speaker_profile(record_key,name,embedding,model_version,is_self,created_at) VALUES(?, '我', '', ?, 1, 0)",arrayOf(self,version))
            val rows=listOf(
                at(9,30) to "我们把日记放在首页吧，ADMH 里点林澈的名字，就能看到以前聊过的事。",
                at(9,31) to "对，类似 Logseq 的双链。周五十点前把原型发我吧。",
                at(12,20) to "今天午饭我付了，六十八。",
                at(18,45) to "护照我放书房了，桌子右边第二个抽屉。",
                at(20,10) to "称了一下，六十五点二公斤。",
            ).mapIndexed { index,(time,text) -> MemorySegment("s$index","demo",time,time+4000,text,
                if(index==1) com.locusable.admh.speaker.SpeakerMatch(status="other")
                else com.locusable.admh.speaker.SpeakerMatch(self,"matched",1f,true),
                speakerIsSelf = index != 1) }
            MemoryStore.saveSegments(context,rows)
            JournalStore.commit(context,rows,listOf(
                EntryDraft(meeting,notes,pages=setOf(project,person,logseq),sources=setOf("s0","s1")),
                EntryDraft(task,kind="todo",sources=setOf("s1"),parentIndex=0),
                EntryDraft(lunch,"午餐支出 68 元。",pages=setOf(person),sources=setOf("s2")),
                EntryDraft(passport,"书房 · 第二个抽屉",pages=setOf(document,room),sources=setOf("s3"),categories=setOf("items")),
                EntryDraft(weight,"晚饭后测量 65.2 kg。",sources=setOf("s4"))))
            JournalStore.saveBlock(context,null,at(16,10,1),EntryDraft("为 ADMH 选择首页布局","和 林澈 约好明天看日记的交互。"),null)
            JournalStore.saveBlock(context,null,at(11,30,2),EntryDraft("试用 Logseq 的日记功能","准备在 ADMH 里尝试按日期查看记录。"),null)
            val db=RecordingDatabase.get(context).readableDatabase
            for (ago in 2L downTo 1L) {
                val earlier = day.copy(date=today.minusDays(ago))
                val prior = JournalStore.blocks(db,earlier.start,earlier.end,ascending=true)
                check(JournalStore.summary(context,earlier,prior,prior.single().body))
            }
            val blocks=JournalStore.blocks(db,day.start,day.end,ascending=true)
            check(JournalStore.summary(context,day,blocks,"标题：定下日记首页的布局\n摘要：$summary\n正文：## 首页设计\n\n打开 ADMH 就能看到当天记录，按时间浏览。\n\n## 随身物品\n\n护照放在书房右侧第二个抽屉。"))
            JournalStore.message(context,true,"ADMH 首页为什么改成日记？")
            JournalStore.message(context,false,"你想打开应用就能顺着时间看今天的事，省去先选分类的步骤。今天和林澈讨论时，你们还决定让同一条记录能从多个页面打开。",
                links=listOf(blocks.first().id),steps=listOf("搜索「ADMH」","读取 ADMH 页面"))
        }
        start()
        waitFor(summary)
        waitFor("定下日记首页的布局")
        nav(R.string.j_todo).assertIsDisplayed()
        ui.onNodeWithText("标题：", substring = true).assertDoesNotExist()
        ui.onNodeWithText("首页设计").assertDoesNotExist()
        waitFor(weight)
        val list = ui.onNode(hasScrollToIndexAction())
        val positions = list.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.IndexForKey]
        val entries = JournalStore.blocks(RecordingDatabase.get(context).readableDatabase, day.start, day.end)
        val indices = listOf(weight, passport, lunch, meeting, task).map { title ->
            positions(entries.single { it.title == title }.id)
        }
        Assert.assertTrue(indices.all { it >= 0 } && indices.zipWithNext().all { (a, b) -> a < b })
        snap("journal")
        list.performScrollToNode(hasText(task))
        waitFor(task)
        ui.onAllNodesWithContentDescription(appText(R.string.j_open)).onFirst().performClick()
        ui.onNodeWithText(task).assertDoesNotExist()
        snap("folded")
        ui.onAllNodesWithContentDescription(appText(R.string.j_open)).onFirst().performClick()
        waitFor(task)
        list.performScrollToIndex(0)
        icon(R.string.j_date)
        ui.onNode(isPopup()).assertIsDisplayed()
        snap("calendar", true)
        icon(R.string.j_prev)
        androidx.test.espresso.Espresso.pressBack()
        ui.onNode(isPopup()).assertDoesNotExist()
        waitFor(summary).performClick()
        waitFor(appText(R.string.j_related))
        waitFor("首页设计")
        waitFor(summary)
        snap("summary")
        waitFor(meeting).performClick()
        waitFor(appText(R.string.j_detail))
        snap("block")
        tap(R.string.j_raw)
        waitFor(formatTranscriptTime(at(9,30),true) + "  " + appText(R.string.speaker_me)).assertIsDisplayed()
        waitFor(formatTranscriptTime(at(9,31),true)).assertIsDisplayed()
        ui.onNodeWithText("今天午饭我付了，六十八。").assertDoesNotExist()
        snap("related-raw")
        back()
        back()
        back()
        icon(R.string.j_search)
        ui.onNode(hasSetTextAction()).performTextInput("ADMH")
        ui.onNode(hasSetTextAction()).performImeAction()
        waitFor("ADMH").performClick()
        waitFor(meeting)
        snap("page")
        back()
        ui.onNode(hasSetTextAction()).assertTextContains("ADMH")
        waitFor(meeting)
        ui.waitForIdle()
        snap("search")
        val question = "ADMH 首页为什么改成日记？"
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(question))
        waitFor(question).performClick()
        waitFor(appText(R.string.j_message))
        back()
        ui.onNode(hasSetTextAction()).assertTextContains("ADMH")
        back()
        tap(R.string.j_chat)
        waitFor("ADMH 首页为什么改成日记？")
        ui.onNodeWithText(meeting).assertDoesNotExist()
        ui.onNodeWithText("ADMH").assertDoesNotExist()
        snap("chat")
        ui.onNodeWithText(appText(R.string.j_process),substring=true).performClick()
        waitFor("读取 ADMH 页面")
        snap("steps")
        ui.onNodeWithText(appText(R.string.j_process), substring = true).performClick()
        ui.onNodeWithText("读取 ADMH 页面").assertDoesNotExist()
        waitFor("ADMH 首页为什么改成日记？")
    }

    @Test fun calendarCanReachLastWeekWithLimitedSpaceBelowAnchor() {
        val last = java.time.LocalDate.of(2026, 3, 31)
        val format = java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.FULL)
            .withLocale(AppLanguage.locale())
        var selected: java.time.LocalDate? = null
        ui.setContent {
            AdmhTheme {
                val window = LocalWindowInfo.current
                val height = with(LocalDensity.current) { 400.dp.roundToPx() }
                val limited = object : WindowInfo by window {
                    override val containerSize = IntSize(window.containerSize.width, height)
                }
                CompositionLocalProvider(LocalWindowInfo provides limited) {
                    Column(Modifier.fillMaxWidth().height(400.dp)) {
                        Spacer(Modifier.weight(1f))
                        MemoryDaySelector(last.withDayOfMonth(1), last, 0, { _, _ -> emptyMap() }) { selected = it }
                        Spacer(Modifier.height(180.dp))
                    }
                }
            }
        }
        icon(R.string.j_date)
        val month = ui.onNodeWithTag("journal_month")
        val scroll = month.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        ui.runOnIdle { Assert.assertTrue(scroll.maxValue() > 0f) }
        ui.onNodeWithContentDescription(last.format(format)).performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle { Assert.assertEquals(last, selected) }
    }

    @Test fun calendarReusesMarkersUntilTheJournalChanges() {
        val day = java.time.LocalDate.of(2026, 12, 18)
        val format = java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.FULL)
            .withLocale(AppLanguage.locale())
        val version = mutableIntStateOf(0)
        val refresh = CompletableDeferred<Unit>()
        var loads = 0
        ui.setContent {
            AdmhTheme {
                MemoryDaySelector(day, day, version.intValue, loadMarkers = { start, end ->
                    Assert.assertTrue(day >= start && day < end)
                    loads++
                    if (version.intValue > 0) refresh.await()
                    mapOf(day to if (version.intValue == 0) CalendarMarker.CONTENT else CalendarMarker.SUMMARY)
                }) {}
            }
        }
        val selected = ui.onNodeWithContentDescription(day.format(format))
        repeat(2) {
            icon(R.string.j_date)
            ui.onNodeWithContentDescription(day.plusDays(1).format(format)).assertIsNotEnabled()
            selected.assertIsSelected().assert(hasStateDescription(appText(R.string.j_has_content))).performClick()
            ui.onNode(isPopup()).assertDoesNotExist()
        }
        ui.runOnIdle {
            Assert.assertEquals(1, loads)
            version.intValue++
        }
        icon(R.string.j_date)
        selected.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        ui.runOnIdle { refresh.complete(Unit) }
        selected.assert(hasStateDescription(appText(R.string.memory_daily_summary)))
        ui.runOnIdle { Assert.assertEquals(2, loads) }
    }

    @Test fun calendarAndEvidence() {
        captureScreens=false
        val due = java.time.ZonedDateTime.now().withHour(23).withMinute(30).withSecond(0).withNano(0)
        val now = due.minusHours(9).toInstant().toEpochMilli()
        runBlocking {
            val source=MemorySegment("source","s",now,now,"Prototype discussion")
            MemoryStore.save(context,source)
            JournalStore.commit(context,listOf(source),listOf(EntryDraft("Meeting",sources=setOf(source.id))))
            Assert.assertTrue(JournalAgent.finishDay(context,{},due.minusNanos(1)) { _, _ -> error("Too early") })
            repeat(3) { JournalStore.saveBlock(context,null,now,EntryDraft("Detail $it", kind = "todo"),null) }
            Assert.assertFalse(JournalAgent.finishDay(context,{},due) { _, entries ->
                Assert.assertEquals(4,entries.size)
                "Updated summary"
            })
            Assert.assertTrue(JournalAgent.finishDay(context,{},due.plusMinutes(16)) { _, _ -> error("Already summarized") })
        }
        start()
        waitFor("Meeting")
        snap("journal")
        val today = java.time.LocalDate.now()
        val date = today.minusMonths(1)
        val format = java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.FULL)
            .withLocale(AppLanguage.locale())
        val heading = ui.onNodeWithContentDescription(appText(R.string.j_date))
        heading.assertTextContains(formatSelectedDay(today, today))
        ui.onNodeWithTag("journal_week").assertDoesNotExist()
        ui.onNodeWithTag("journal_month").assertDoesNotExist()
        val firstEntryBounds = waitFor("Updated summary").getUnclippedBoundsInRoot()
        icon(R.string.j_date)
        ui.onNode(isPopup()).assertIsDisplayed()
        ui.onNodeWithTag("journal_month").assertIsDisplayed()
        ui.onNodeWithContentDescription(today.format(format)).assertIsSelected()
        ui.onNodeWithContentDescription(appText(R.string.j_next)).assertIsNotEnabled()
        icon(R.string.j_prev)
        waitFor(formatCalendarMonth(java.time.YearMonth.from(date))).assertIsDisplayed()
        Assert.assertEquals(firstEntryBounds, waitFor("Updated summary").getUnclippedBoundsInRoot())
        androidx.test.espresso.Espresso.pressBack()
        ui.onNode(isPopup()).assertDoesNotExist()
        heading.assertTextContains(formatSelectedDay(today, today))
        icon(R.string.j_date)
        waitFor(formatCalendarMonth(java.time.YearMonth.from(today))).assertIsDisplayed()
        icon(R.string.j_prev)
        ui.onNodeWithContentDescription(date.format(format)).performClick()
        waitFor(appText(R.string.j_noentries))
        ui.onNode(isPopup()).assertDoesNotExist()
        heading.assertTextContains(formatSelectedDay(date, today))
        nav(R.string.j_todo).performClick()
        waitFor(appText(R.string.j_task_open) + "  3")
        nav(R.string.j_journal).performClick()
        heading.assertTextContains(formatSelectedDay(date, today))
        ui.onNodeWithContentDescription(appText(R.string.cat_title)).assertDoesNotExist()
        ui.onNodeWithTag("journal_week").assertDoesNotExist()
        icon(R.string.j_date)
        ui.onNodeWithContentDescription(date.format(format)).assertIsSelected()
        icon(R.string.j_next)
        ui.onNodeWithContentDescription(today.format(format)).performClick()
        ui.onNode(isPopup()).assertDoesNotExist()
        waitFor("Meeting")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Detail 2"))
        waitFor("Detail 2").assertIsDisplayed()
        heading.assertIsDisplayed().assertTextContains(formatSelectedDay(today, today))
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        waitFor("Updated summary")
        tap(R.string.memory_daily_summary)
        waitFor(appText(R.string.j_related))
        snap("summary")
        waitFor("Meeting").performClick()
        waitFor(appText(R.string.j_detail))
        val sources = hasStateDescription(context.resources.getQuantityString(R.plurals.j_transcript_count, 1, 1))
        ui.waitUntil(6000) { ui.onAllNodes(sources).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(sources).assertHasClickAction().assertIsDisplayed()
        ui.onNodeWithText("Prototype discussion").assertDoesNotExist()
        snap("block")
        ui.onNode(sources).performClick()
        waitFor("Prototype discussion")
        snap("raw")
        ui.onNodeWithText("Meeting").assertDoesNotExist()
        back()
        waitFor(appText(R.string.j_detail))
    }

    @Test fun generatedPagesHaveNoManualCreationActions() {
        captureScreens = false
        val now = System.currentTimeMillis()
        runBlocking {
            val source = MemorySegment("generated", "s", now, now, "讨论 ADMH 设计")
            MemoryStore.save(context, source)
            JournalStore.commit(context, listOf(source),
                listOf(EntryDraft("讨论产品设计", sources=setOf(source.id), newPages=setOf("ADMH"))))
        }
        start()
        waitFor("讨论产品设计")
        ui.onNodeWithContentDescription("添加记录").assertDoesNotExist()
        icon(R.string.j_search)
        ui.onNode(hasSetTextAction()).performTextInput("ADMH")
        ui.onNode(hasSetTextAction()).performImeAction()
        waitFor("ADMH").assertHasClickAction().assertTextContains(context.resources.getQuantityString(R.plurals.j_count, 1, 1))
        ui.onNodeWithContentDescription("新建页面").assertDoesNotExist()
        waitFor("ADMH").performClick()
        waitFor("讨论产品设计")
        waitFor("ADMH").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        waitFor(appText(R.string.j_pages)).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
        ui.onNodeWithText("添加到今天").assertDoesNotExist()
        ui.onNodeWithContentDescription("编辑").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        waitFor("讨论产品设计").performClick()
        waitFor(appText(R.string.j_detail))
        ui.onNodeWithText("添加子记录").assertDoesNotExist()
        ui.onNodeWithContentDescription("编辑").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.onNodeWithText("关联").assertDoesNotExist()
        ui.onNodeWithText("手动添加").assertDoesNotExist()
    }

    @Test fun transcriptShowsStaticTitlesBelowSpeechAndExcludesTheCurrentEntry() {
        val at = java.time.LocalDate.now().atTime(10, 35, 7).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val self = MemorySegment("a", "s", at, at + 1000, "确认排期",
            speaker = com.locusable.admh.speaker.SpeakerMatch(status = "matched"), speakerIsSelf = true)
        val unknown = self.copy(id = "b", startedAt = at - 5000, text = "再看一版",
            speaker = self.speaker.copy(status = "overlap"))
        val opened = mutableListOf<String>()
        ui.setContent { AdmhTheme {
            Column {
                TranscriptRow(self, listOf("meeting" to "项目周会"), showTags = false,
                    includeDate = false, markLowInfo = false, sourceBlock = null) { opened.add(it) }
                TranscriptRow(unknown, listOf("meeting" to "项目周会", "plan" to "排期"),
                    showTags = false, includeDate = false, markLowInfo = false, sourceBlock = "meeting") { opened.add(it) }
            }
        } }
        val me = appText(R.string.speaker_me)
        val right = ui.onNodeWithText("确认排期", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val left = ui.onNodeWithText("再看一版", useUnmergedTree = true).getUnclippedBoundsInRoot()
        Assert.assertTrue(right.left > left.right)
        ui.onNodeWithText("10:35:07  $me").assertHasNoClickAction()
        ui.onNodeWithText("确认排期").assertHasNoClickAction().performTouchInput { click() }
        ui.onNodeWithText("10:35:02").assertIsDisplayed()
        ui.onNodeWithText("10:35:02  $me").assertDoesNotExist()
        ui.onNodeWithText("再看一版").assertHasNoClickAction()
        val mine = ui.onNodeWithText("项目周会").assertHasNoClickAction()
        val other = ui.onNodeWithText("排期").assertHasNoClickAction()
        Assert.assertTrue(mine.getUnclippedBoundsInRoot().top >= right.bottom + 11.dp)
        Assert.assertTrue(other.getUnclippedBoundsInRoot().top >= left.bottom + 11.dp)
        mine.performTouchInput { click() }
        other.performTouchInput { click() }
        ui.runOnIdle { Assert.assertTrue(opened.isEmpty()) }
    }

    @Test fun multipleTranscriptTitlesExpandInPlaceOnNarrowScreens() {
        val source = MemorySegment("a", "s", 0, 1000, "下午去江边拍照。")
        val title = "沿江栈道散步路线和傍晚拍摄地点的安排"
        val links = listOf("skip" to "当前记录", "a" to title, "b" to "集合时间", "c" to "日落机位")
        val opened = mutableListOf<String>()
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                AdmhTheme {
                    Column(Modifier.width(260.dp).verticalScroll(rememberScrollState())) {
                        TranscriptRow(source, links, showTags = false, includeDate = false,
                            markLowInfo = false, sourceBlock = "skip") { opened.add(it) }
                    }
                }
            }
        }
        val speech = ui.onNodeWithText(source.text).assertHasNoClickAction()
        val original = speech.getUnclippedBoundsInRoot()
        val count = appText(R.string.j_reference_total, 3)
        val preview = ui.onNodeWithText(title, useUnmergedTree = true)
        ui.onNodeWithText("当前记录").assertDoesNotExist()
        ui.onNodeWithText("日落机位").assertDoesNotExist()
        Assert.assertTrue(textLayout(preview).isLineEllipsized(0))
        val badge = textLayout(ui.onNodeWithText(count, useUnmergedTree = true))
        Assert.assertEquals(1, badge.lineCount)
        Assert.assertEquals(count.length, badge.getLineEnd(0, visibleEnd = true))
        Assert.assertTrue(badge.getLineRight(0) <= badge.size.width)
        ui.onNodeWithText(count).assertIsDisplayed().performClick()
        ui.onNodeWithText("集合时间").assertHasNoClickAction().performTouchInput { click() }
        ui.onNodeWithText("日落机位").assertIsDisplayed().assertHasNoClickAction()
        val fullTitle = textLayout(preview)
        Assert.assertTrue(fullTitle.lineCount > 1)
        Assert.assertEquals(title.length, fullTitle.getLineEnd(fullTitle.lineCount - 1, visibleEnd = true))
        Assert.assertEquals(original, speech.getUnclippedBoundsInRoot())
        ui.onNodeWithText(appText(R.string.j_hide)).performClick()
        ui.onNodeWithText("日落机位").assertDoesNotExist()
        ui.onNodeWithText(count).assertIsDisplayed()
        ui.runOnIdle { Assert.assertTrue(opened.isEmpty()) }
    }

    @Test fun transcriptAliasAndSmallerNameStillOpenOnlyTheEntity() {
        val segment = MemorySegment("a", "s", 0, 1000, "小康说周五下午一起去杭州看新版本的页面设计。")
        val display = TranscriptEntities(listOf(JournalPage("person", "康明", "", aliases = listOf("小康")),
            JournalPage("place", "杭州", ""))).display(segment.text)
        val routes = mutableListOf<String>()
        ui.setContent { AdmhTheme {
            Column(Modifier.width(230.dp)) {
                TranscriptRow(segment, listOf("meeting" to "项目周会"), showTags = false,
                    includeDate = false, markLowInfo = false, sourceBlock = null, display = display) { routes.add(it) }
            }
        } }
        val text = "小康（康明）说周五下午一起去杭州看新版本的页面设计。"
        val node = ui.onNodeWithText(text, useUnmergedTree = true)
        val layout = textLayout(node)
        Assert.assertTrue(layout.lineCount > 1)
        Assert.assertFalse(layout.hasVisualOverflow)
        val alias = layout.layoutInput.text.spanStyles.first { it.start == 0 && it.end == 2 }.item
        Assert.assertNull(alias.fontWeight)
        Assert.assertEquals(TextDecoration.Underline, alias.textDecoration)
        val hint = layout.layoutInput.text.spanStyles.first { it.start == 2 && it.end == 6 }.item
        Assert.assertEquals(TextDecoration.Underline, hint.textDecoration)
        Assert.assertTrue(hint.fontSize.value < layout.layoutInput.style.fontSize.value)
        Assert.assertTrue(hint.color.alpha in 0.6f..0.85f)
        for (offset in listOf(0, 3, text.indexOf('去'), text.indexOf('杭'), text.indexOf('看'), text.lastIndex - 1)) {
            val target = layout.getBoundingBox(offset).center
            node.performTouchInput { click(target) }
        }
        ui.runOnIdle {
            Assert.assertEquals(listOf("page/person", "page/person", "page/place"), routes)
        }
    }

    @Test fun transcriptBubblesKeepShortTextCompactAndLongTextOnItsOwnSide() {
        val short = MemorySegment("a", "s", 0, 1000, "收到",
            speaker = com.locusable.admh.speaker.SpeakerMatch(status = "matched"), speakerIsSelf = true)
        val long = short.copy(id = "b", text = "确定方案以后再把完整的原型发给项目组，一起确认下周的上线计划。")
        val unconfirmed = short.copy(id = "c", text = "明白", speakerIsSelf = false)
        ui.setContent { AdmhTheme {
            Column(Modifier.width(280.dp).testTag("transcriptList")) {
                for (segment in listOf(short, long, unconfirmed)) {
                    TranscriptRow(segment, emptyList(), showTags = true,
                        includeDate = true, markLowInfo = false, sourceBlock = null) {}
                }
            }
        } }
        val list = ui.onNodeWithTag("transcriptList").getUnclippedBoundsInRoot()
        val first = ui.onNodeWithText(short.text).getUnclippedBoundsInRoot()
        val second = ui.onNodeWithText(long.text).getUnclippedBoundsInRoot()
        val third = ui.onNodeWithText(unconfirmed.text).getUnclippedBoundsInRoot()
        Assert.assertEquals(first.right, second.right)
        Assert.assertTrue(first.left > second.left && second.left > third.left)
        Assert.assertTrue(second.right < list.right && third.left > list.left)
        Assert.assertTrue(first.bottom < second.top && second.bottom < third.top)
    }

    @Test fun transcriptTagsStayWithTimeAndOutOfTheOriginalText() {
        captureScreens = false
        val now = System.currentTimeMillis()
        val speech = "周五上午约好一起看产品原型"
        runBlocking {
            MemoryStore.save(context, MemorySegment("audio", "s", now, now, speech,
                audioTags = com.locusable.admh.domain.memory.AudioTags("happy", "laughter")))
        }
        start()
        icon(R.string.j_search)
        ui.onNode(hasSetTextAction()).performTextInput(speech)
        ui.onNode(hasSetTextAction()).performImeAction()
        val body = waitFor(speech).assertIsDisplayed().getUnclippedBoundsInRoot()
        val label = appText(R.string.audio_emotion_tag, appText(R.string.audio_emotion_happy))
        val tag = ui.onNodeWithContentDescription(label).assertIsDisplayed().getUnclippedBoundsInRoot()
        Assert.assertTrue(tag.bottom <= body.top)
        ui.onNodeWithContentDescription(appText(R.string.audio_event_tag,
            appText(R.string.audio_event_laughter))).assertIsDisplayed()
    }

    @Test fun searchDistinguishesSubtopicsAndConversationAuthorsWithoutAddingParentResults() {
        captureScreens = false
        val now = System.currentTimeMillis()
        runBlocking {
            val root = JournalStore.saveBlock(context, null, now, EntryDraft("产品周会"), null)
            JournalStore.saveBlock(context, null, now, EntryDraft("原型定稿"), root)
            JournalStore.message(context, true, "原型什么时候发")
            JournalStore.message(context, false, "周五发原型")
        }
        start()
        icon(R.string.j_search)
        ui.onNode(hasSetTextAction()).performTextInput("原型")
        ui.onNode(hasSetTextAction()).performImeAction()
        waitFor("原型定稿").assertHasClickAction().assertTextContains(appText(R.string.j_subtopic), substring = true)
        ui.onNodeWithText("产品周会").assertDoesNotExist()
        waitFor("周五发原型").assertTextContains(appText(R.string.j_assistant), substring = true)
        waitFor("原型什么时候发").assertTextContains(appText(R.string.speaker_me), substring = true)
        waitFor("原型定稿").performClick()
        waitFor("产品周会").assertHasClickAction()
    }

    @Test fun aSingleLongCategoryIsSelectedOnOpen() {
        val db = RecordingDatabase.get(context).readableDatabase
        val initial = JournalCategories.list(db)
        val name = "Mountain hiking routes and equipment"
        runBlocking {
            JournalCategories.save(context, initial, initial.single(), name, "Trail notes", "pin").apply(context)
        }
        start()
        categoryButton().performClick()
        waitFor(name).assertIsSelected()
        waitFor(appText(R.string.cat_none_yet))
        ui.onNode(isPopup()).assertDoesNotExist()
        ui.onNodeWithText(name).assertIsSelected()
        nav(R.string.j_todo).performClick()
        ui.onNodeWithText(name).assertDoesNotExist()
        nav(R.string.cat_title).performClick()
        waitFor(name).assertIsSelected()
    }

    @Test fun manyCategoriesUseAPickerAndRestoreEachSearch() {
        val db = RecordingDatabase.get(context).readableDatabase
        val zh = AppLanguage.locale().language == "zh"
        val names = if (zh) listOf("项目进展", "日常开销", "阅读笔记", "旅行计划", "每周训练与户外活动记录")
            else listOf("Projects", "Expenses", "Reading", "Trips", "Weekly training and outdoor activities")
        runBlocking {
            for ((name, icon) in names.zip(listOf("work", "wallet", "book", "pin", "heart"))) {
                JournalCategories.save(context, JournalCategories.list(db), null, name, name, icon).apply(context)
            }
            JournalStore.saveBlock(context, null, System.currentTimeMillis(),
                EntryDraft(if (zh) "周末徒步" else "Weekend hike", if (zh) "沿河走了五公里" else "5 km along the river",
                    categories = setOf(JournalCategories.list(db).last().id)), null)
        }
        start()
        categoryButton().performClick()
        val tasks = nav(R.string.j_todo).assertIsNotSelected()
        val initial = JournalCategories.list(db).first().name
        val button = waitFor(initial).assertIsDisplayed().assertIsSelected()
        val pickerBounds = button.fetchSemanticsNode().boundsInRoot
        ui.onNodeWithText(names.first()).assertDoesNotExist()
        ui.onNodeWithText(appText(R.string.j_task_empty)).assertDoesNotExist()
        snap("categories-initial")
        for (label in listOf(initial)) {
            val layout = textLayout(ui.onNodeWithText(label, useUnmergedTree = true))
            Assert.assertEquals(label, 1, layout.lineCount)
            Assert.assertFalse(label, layout.isLineEllipsized(0))
            Assert.assertEquals(label, label.length, layout.getLineEnd(0, visibleEnd = true))
        }
        fun pick(name: String) {
            ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(isPopup())).performScrollToNode(hasText(name))
            ui.onNode(hasText(name) and hasAnyAncestor(isPopup())).assertIsDisplayed().performClick()
            ui.onNode(isPopup()).assertDoesNotExist()
        }
        button.performClick()
        pick(names.last())
        waitFor(if (zh) "周末徒步" else "Weekend hike")
        val current = ui.onNodeWithText(names.last()).assertIsSelected()
        Assert.assertEquals(pickerBounds.width, current.fetchSemanticsNode().boundsInRoot.width, 1f)
        val text = textLayout(ui.onNodeWithText(names.last(), useUnmergedTree = true))
        Assert.assertEquals(1, text.lineCount)
        if (text.layoutInput.constraints.maxWidth < text.multiParagraph.intrinsics.maxIntrinsicWidth) {
            Assert.assertTrue(text.isLineEllipsized(0))
        }
        tasks.assertIsDisplayed().assertIsNotSelected()
        snap("categories-selected")
        current.performClick()
        ui.onNode(hasText(names.last()) and hasAnyAncestor(isPopup())).assertIsSelected().assertIsDisplayed()
        val fullName = ui.onNode(hasText(names.last()) and hasAnyAncestor(isPopup()), useUnmergedTree = true)
        Assert.assertFalse(textLayout(fullName).hasVisualOverflow)
        Assert.assertEquals(pickerBounds, current.fetchSemanticsNode().boundsInRoot)
        snap("categories-picker", dialog = true)
        androidx.test.espresso.Espresso.pressBack()
        ui.onNode(isPopup()).assertDoesNotExist()
        current.assertIsSelected()
        icon(R.string.cat_search)
        val search = ui.onNode(hasSetTextAction())
        search.performTextInput("river")
        current.performClick()
        pick(names.first())
        search.assert(hasText("river").not())
        search.performTextInput("review")
        ui.onNodeWithText(names.first()).performClick()
        pick(names.last())
        search.assertTextContains("river")
        icon(R.string.j_task_close_search)
        tasks.performClick()
        tasks.assertIsSelected()
        waitFor(appText(R.string.j_task_empty))
        nav(R.string.cat_title).performClick()
        waitFor(names.last()).assertIsSelected()
        if (ui.onAllNodesWithContentDescription(appText(R.string.cat_manage)).fetchSemanticsNodes().isNotEmpty()) {
            icon(R.string.cat_manage)
            tap(R.string.cat_create)
            ui.waitUntil(6000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 2 }
            tap(R.string.cat_cancel)
            tap(R.string.cat_done)
            waitFor(names.last()).assertIsSelected()
        }
    }

    @Test fun taskSearchKeepsResultsAndSelectionWhenKeyboardLeavesLittleHeight() {
        val compact = mutableStateOf(false)
        val title = "Pack tent"
        runBlocking {
            JournalStore.saveBlock(context, null, System.currentTimeMillis(), EntryDraft(title, kind = "todo"), null)
        }
        ui.setContent {
            val activity = LocalContext.current
            val wrapped = androidx.compose.runtime.remember(activity) { wrappedContext(activity) }
            CompositionLocalProvider(LocalContext provides wrapped, LocalCompactIme provides compact.value) {
                AdmhTheme {
                    Box(Modifier.fillMaxWidth().height(if (compact.value) 160.dp else 520.dp)) {
                        JournalTasksPage(java.time.LocalDate.now(), java.time.ZoneId.systemDefault(), PaddingValues(0.dp)) {}
                    }
                }
            }
        }
        val open = appText(R.string.j_task_open) + "  1"
        waitFor(open).assertIsSelected()
        icon(R.string.j_task_search)
        val search = ui.onNode(hasSetTextAction())
        search.performTextInput("tent")
        ui.runOnIdle { compact.value = true }
        ui.onNodeWithText(appText(R.string.j_todo)).assertDoesNotExist()
        ui.onNodeWithText(open).assertDoesNotExist()
        waitFor(title).assertIsDisplayed()
        search.performTextReplacement("zzz")
        waitFor(appText(R.string.no_results)).assertIsDisplayed()
        search.performTextReplacement("tent")
        waitFor(title).assertIsDisplayed()
        ui.runOnIdle { compact.value = false }
        ui.onNodeWithText(appText(R.string.j_todo)).assertDoesNotExist()
        waitFor(open).assertIsSelected()
        search.assertTextContains("tent")
        waitFor(title).assertIsDisplayed()
    }

    @Test fun providerDropdownFitsAboveLowFieldAndKeepsCustomAddressEditable() {
        val provider = mutableStateOf(AiProvider.OPENAI)
        val address = mutableStateOf("")
        val custom = appText(R.string.ai_custom_provider)
        ui.setContent {
            AdmhTheme {
                Box(Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 20.dp).padding(bottom = 180.dp),
                    contentAlignment = Alignment.BottomCenter) {
                    AiProviderField(provider.value, provider.value.baseUrl.ifEmpty { address.value }, "responses", true,
                        onEdit = { address.value = it }, onSelect = { provider.value = it })
                }
            }
        }
        val preset = ui.onNode(hasText(AiProvider.OPENAI.baseUrl) and !hasAnyAncestor(isPopup()))
        val before = preset.getUnclippedBoundsInRoot()
        preset.performClick()
        ui.onNode(isPopup()).assertIsDisplayed()
        ui.onNodeWithText("OpenAI").assertIsSelected().assertIsDisplayed()
        snap("provider-picker", dialog = true)
        val url = ui.onNode(hasText(AiProvider.OPENAI.baseUrl) and hasAnyAncestor(isPopup()), useUnmergedTree = true)
        Assert.assertFalse(textLayout(url.assertIsDisplayed()).hasVisualOverflow)
        val menu = ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(isPopup()))
        val range = menu.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        ui.runOnIdle { Assert.assertEquals(0f, range.maxValue(), 0f) }
        Assert.assertEquals(before, preset.getUnclippedBoundsInRoot())
        ui.onNodeWithText(custom).assertIsDisplayed().performClick()
        ui.onNode(isPopup()).assertDoesNotExist()
        val field = ui.onNode(hasSetTextAction())
        field.performTextInput("https://example.org/v1")
        val trigger = ui.onNode(hasContentDescription(appText(R.string.ai_base_url)) and !hasSetTextAction())
        trigger.performClick()
        ui.onNodeWithText(custom).assertIsSelected().assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        field.assertTextContains("https://example.org/v1")
        trigger.performClick()
        ui.onNodeWithText("DeepSeek").performClick()
        ui.onNodeWithText(AiProvider.DEEPSEEK.baseUrl).assertIsDisplayed()
        ui.onNode(isPopup()).assertDoesNotExist()
    }

    @Test fun categoryBadgesOpenDetailsAndCategoriesStartOnTheFirstCategory() {
        val db=RecordingDatabase.get(context).readableDatabase
        val category=JournalCategories.list(db).single()
        val extra=runBlocking {
            JournalCategories.save(context,listOf(category),null,"摄影器材","相机和配件","pin").apply(context)
            JournalCategories.list(db).last()
        }
        val now=System.currentTimeMillis()
        val yesterday=now-86_400_000L
        val previous=MemorySegment("bag","s",yesterday,yesterday,"读卡器我放在相机包的侧袋里了。")
        val current=MemorySegment("drawer","s",now,now,"把读卡器收到书房第二个抽屉了。")
        runBlocking {
            MemoryStore.saveSegments(context,listOf(previous,current))
            JournalStore.saveBlock(context,null,now-3*86_400_000L,
                EntryDraft("读卡器","书桌右侧",categories=setOf(category.id)),null)
            JournalStore.saveBlock(context,null,now-2*86_400_000L,
                EntryDraft("相机","读卡器旁边",categories=setOf(category.id)),null)
            JournalStore.saveBlock(context,null,yesterday,
                EntryDraft("读卡器","相机包侧袋",sources=setOf(previous.id),categories=setOf(category.id)),null)
            JournalStore.saveBlock(context,null,now,
                EntryDraft("读卡器","书房第二个抽屉",sources=setOf(current.id),categories=setOf(category.id,extra.id)),null)
        }
        start()
        waitFor("读卡器")
        categoryButton().assert(hasText("0").not())
        ui.onNodeWithText(category.name).assertDoesNotExist()
        ui.onNodeWithContentDescription(category.name).performClick()
        waitFor(appText(R.string.cat_timeline)).assertIsDisplayed()
        ui.onNodeWithText(category.name).assertIsDisplayed()
        ui.onNodeWithText("书房第二个抽屉").assertHasClickAction()
        ui.onNodeWithContentDescription(category.name).assertDoesNotExist()
        ui.onNodeWithText(extra.name).assertDoesNotExist()
        ui.onNodeWithText(appText(R.string.j_detail)).assertDoesNotExist()
        val newer = waitFor("相机包侧袋").getUnclippedBoundsInRoot()
        val older = waitFor("书桌右侧").assertHasNoClickAction().getUnclippedBoundsInRoot()
        Assert.assertTrue(newer.top < older.top)
        ui.onNodeWithText("读卡器旁边").assertDoesNotExist()
        ui.onNodeWithText(appText(R.string.j_todo)).assertDoesNotExist()
        ui.onNode(hasText(appText(R.string.j_raw)) or hasContentDescription(appText(R.string.j_raw))).assertDoesNotExist()
        snap("category-history")
        waitFor("相机包侧袋").performClick()
        waitFor(previous.text).assertIsDisplayed()
        ui.onNodeWithText(current.text).assertDoesNotExist()
        back()
        waitFor(appText(R.string.cat_timeline))
        ui.onNodeWithText(appText(R.string.cat_current),substring=true).assertTextContains("书房第二个抽屉").performClick()
        waitFor(current.text).assertIsDisplayed()
        ui.onNodeWithText(previous.text).assertDoesNotExist()
        back()
        waitFor(appText(R.string.cat_timeline))
        icon(R.string.back)
        categoryButton().performClick()
        nav(R.string.cat_title).assertIsSelected()
        waitFor(category.name).assertIsSelected()
        ui.onNodeWithText(appText(R.string.j_task_empty)).assertDoesNotExist()
        waitFor(extra.name).performClick()
        waitFor("读卡器").assertTextContains("书房第二个抽屉")
        icon(R.string.cat_search)
        val search = ui.onNode(hasSetTextAction())
        search.performTextInput("抽屉")
        search.performImeAction()
        waitFor("读卡器").performClick()
        waitFor(appText(R.string.cat_timeline))
        ui.onNodeWithText(extra.name).assertIsDisplayed().assertHasNoClickAction()
        ui.onNodeWithText("相机包侧袋").assertDoesNotExist()
        ui.onNodeWithText("书桌右侧").assertDoesNotExist()
        ui.onNodeWithText(category.name).assertDoesNotExist()
        ui.onNodeWithContentDescription(extra.name).assertDoesNotExist()
        back()
        waitFor("读卡器")
        search.assertTextContains("抽屉")
        icon(R.string.j_task_close_search)
        waitFor(extra.name).assertIsSelected()
        tap(R.string.cat_manage)
        waitFor(appText(R.string.cat_management))
        waitFor(extra.description).assertTextContains(extra.name).performClick()
        waitFor(appText(R.string.cat_edit))
        tap(R.string.cat_cancel)
        waitFor(appText(R.string.cat_management))
        tap(R.string.cat_done)
        icon(R.string.cat_create)
        ui.waitUntil(6000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 2 }
        tap(R.string.cat_cancel)
        waitFor(extra.name).assertIsSelected()
    }

    @Test fun categorizedEntriesRemainSearchable() {
        captureScreens=false
        val now=System.currentTimeMillis()
        runBlocking {
            for (draft in listOf(EntryDraft("Send report",kind="todo"),EntryDraft("Lunch","18.20 CNY"),
                EntryDraft("Passport","Desk",categories=setOf("items")),EntryDraft("Weight","65.2 kg"))) {
                JournalStore.saveBlock(context,null,now,draft,null)
            }
        }
        start()
        waitFor("Send report")
        categoryButton().assertIsDisplayed()
        icon(R.string.j_search)
        ui.onNode(hasSetTextAction()).performTextInput("Desk")
        waitFor("Passport")
        snap("search")
    }

    @Test fun journalJumpKeepsTheReadingPositionAndDistinguishesUpdatesAcrossTabs() {
        captureScreens = false
        val startTime = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        fun add(i: Int) = runBlocking {
            JournalStore.saveBlock(context, null, startTime + i * 1000L, EntryDraft("Entry number $i"), null)
        }
        repeat(30) { add(it) }
        start()
        waitFor("Entry number 29").assertIsDisplayed()
        ui.onNodeWithText(appText(R.string.j_back_to_top)).assertDoesNotExist()
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(12)
        waitFor("Entry number 17").assertIsDisplayed()
        waitFor(appText(R.string.j_back_to_top)).performClick()
        waitFor("Entry number 29").assertIsDisplayed()
        add(30)
        waitFor("Entry number 30").assertIsDisplayed()
        ui.onNodeWithText(appText(R.string.j_view_new_entries)).assertDoesNotExist()
        list.performScrollToIndex(13)
        waitFor(appText(R.string.j_back_to_top))
        add(31)
        waitFor(appText(R.string.j_view_new_entries)).assertIsDisplayed()
        waitFor("Entry number 17").assertIsDisplayed()
        nav(R.string.cat_title).performClick()
        ui.onNodeWithText(appText(R.string.j_view_new_entries)).assertDoesNotExist()
        add(32)
        tap(R.string.j_journal)
        waitFor("Entry number 17").assertIsDisplayed()
        waitFor(appText(R.string.j_view_new_entries)).performClick()
        waitFor("Entry number 32").assertIsDisplayed()
        ui.onNodeWithText(appText(R.string.j_view_new_entries)).assertDoesNotExist()
        list.performScrollToIndex(10)
        waitFor(appText(R.string.j_back_to_top)).assertIsDisplayed()
    }

    @Test fun transcriptSearchScrollsBeyondFirstBatch() {
        captureScreens = false
        val startTime = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        runBlocking {
            MemoryStore.saveSegments(context, List(85) { i ->
                MemorySegment("part$i", "session", startTime+i*1000L, startTime+i*1000L+900, "Transcript number $i")
            })
        }
        start()
        icon(R.string.j_search)
        ui.onNode(hasSetTextAction()).performTextInput("Transcript number")
        ui.onNode(hasSetTextAction()).performImeAction()
        waitFor("Transcript number 84")
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(80)
        ui.onNodeWithText(appText(R.string.j_back_to_top)).assertDoesNotExist()
        waitFor("Transcript number 5")
        ui.waitUntil(6000) {
            list.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.IndexForKey]("raw/part0") >= 0
        }
        list.performScrollToNode(hasText("Transcript number 0"))
        waitFor("Transcript number 0").assertIsDisplayed()
    }

    @Test fun dailySummaryDetailRendersMarkdownAtPhoneWidth() {
        val body = """
            ## 出发前

            - [x] 带上相机
            - [ ] 记得取票

            ---

            | 车次 | 站点 |
            | --- | --- |
            | G12 | 南站 |

            ![站台](https://example.org/station.png)
        """.trimIndent()
        val content = DailySummary("回家的 **车票**", "周五就能回家了。", body).markdown()
        val parsed = runBlocking { com.locusable.admh.ui.assistant.PreparedMarkdown.prepare(content) }
        ui.setContent {
            AdmhTheme {
                Column(Modifier.width(300.dp).verticalScroll(rememberScrollState())) {
                    com.locusable.admh.ui.assistant.ConversationMessageText(
                        content, fromUser = false, prepared = parsed, journalSummary = true,
                    )
                }
            }
        }
        for (word in listOf("回家的 车票", "周五就能回家了。", "出发前", "带上相机", "记得取票", "南站")) {
            ui.onNodeWithText(word, substring = true).performScrollTo().assertIsDisplayed()
        }
        ui.onNodeWithText("example.org", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.onNodeWithText("**车票**", substring = true).assertDoesNotExist()
    }

    @Test fun markdownRendersWhileAnswerIsStillStreaming() {
        val content = androidx.compose.runtime.mutableStateOf("## 本周进展")
        ui.setContent {
            AdmhTheme {
                com.locusable.admh.ui.assistant.ConversationMessageText(
                    content.value, fromUser = false, streaming = true
                )
            }
        }
        waitFor("本周进展").assertIsDisplayed()
        ui.runOnIdle { content.value += "\n\n**原型已完成**" }
        waitFor("原型已完成").assertIsDisplayed()
        ui.onNodeWithText("本周进展").assertIsDisplayed()
        ui.onNodeWithText("**原型已完成**").assertDoesNotExist()
    }

    @Test fun outgoingBubblesKeepTheirInsetsWhileAssistantTextAndTimeAlignToThePage() {
        val outgoing = JournalMessage(1L, true, "收到", emptyList(), emptyList(), 0)
        val longer = outgoing.copy(id = 2L, text = "确认后把完整的方案和讨论结果一起发到项目组，周五再同步进度。")
        val segment = MemorySegment("a", "s", 0, 1000, "原文",
            speaker = com.locusable.admh.speaker.SpeakerMatch(status = "matched"), speakerIsSelf = true)
        ui.setContent { AdmhTheme {
            Column(Modifier.width(280.dp).testTag("messages")) {
                TranscriptRow(segment, emptyList(), false, false, false, null) {}
                ChatMessage(outgoing, null, false) {}
                ChatMessage(longer, null, false) {}
                AssistantReply("**已保存**", emptyList(), false, running = false, time = "12:00") {}
            }
        } }
        val incoming = waitFor("已保存").getUnclippedBoundsInRoot()
        val list = ui.onNodeWithTag("messages").getUnclippedBoundsInRoot()
        val original = ui.onNodeWithText(segment.text).getUnclippedBoundsInRoot()
        val short = ui.onNodeWithText(outgoing.text).getUnclippedBoundsInRoot()
        val long = ui.onNodeWithText(longer.text).getUnclippedBoundsInRoot()
        Assert.assertEquals(original.right, short.right)
        Assert.assertEquals(short.right, long.right)
        Assert.assertTrue(short.left > long.left && long.left > incoming.left)
        Assert.assertEquals(list.left, incoming.left)
        Assert.assertEquals(list.left, ui.onNodeWithText("12:00").getUnclippedBoundsInRoot().left)
    }

    @Test fun streamingAnswerKeepsStepsOpenAndDoesNotClaimCompletionEarly() {
        val running = androidx.compose.runtime.mutableStateOf(true)
        val paragraph = "周五上午十点前把两版原型发到项目组，确认后一起安排下周的讨论。".repeat(2)
        ui.setContent { AdmhTheme {
            Column(Modifier.width(280.dp).testTag("answer")) {
                AssistantReply("**本周安排**\n\n$paragraph", listOf("查询日记"), expanded = true, running = running.value,
                    time = if (running.value) null else "12:30") {}
            }
        } }
        val page = ui.onNodeWithTag("answer").getUnclippedBoundsInRoot()
        fun checkAnswerWidth() {
            val body = waitFor(paragraph).getUnclippedBoundsInRoot()
            Assert.assertEquals(page.left, body.left)
            Assert.assertEquals(page.right, body.right)
        }
        waitFor("本周安排").assertIsDisplayed()
        checkAnswerWidth()
        ui.onNodeWithText("查询日记").assertIsDisplayed()
        ui.runOnIdle { running.value = false }
        waitFor("本周安排").assertIsDisplayed()
        ui.onNodeWithText("查询日记").assertIsDisplayed()
        checkAnswerWidth()
    }

    @Test fun enteringChatAndReturningFromHistoryShowTheEndOfMarkdown() {
        captureScreens = false
        runBlocking {
            repeat(40) { JournalStore.message(context, true, "Earlier $it") }
            JournalStore.message(context, false, "## 进展\n\n" + "长段落。".repeat(600) + "\n\n**最新结论**")
        }
        start()
        tap(R.string.j_chat)
        waitFor("最新结论").assertIsDisplayed()
        val viewport = ui.onNode(hasScrollToIndexAction()).getUnclippedBoundsInRoot()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        waitFor("Earlier 20").assertIsDisplayed()
        Assert.assertEquals(viewport, ui.onNode(hasScrollToIndexAction()).getUnclippedBoundsInRoot())
        icon(R.string.j_back_to_latest)
        waitFor("最新结论").assertIsDisplayed()
        ui.onNodeWithContentDescription(appText(R.string.j_back_to_latest)).assertDoesNotExist()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        ui.onNode(isSelected() and hasText(appText(R.string.j_chat))).performClick()
        waitFor("最新结论").assertIsDisplayed()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        nav(R.string.cat_title).performClick()
        tap(R.string.j_chat)
        waitFor("最新结论").assertIsDisplayed()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        icon(R.string.j_search)
        waitFor(appText(R.string.j_search))
        back()
        waitFor("最新结论").assertIsDisplayed()
    }

    @Test fun sendAndLongReplyFollowTheEndEvenFromHistory() {
        captureScreens = false
        runBlocking { repeat(32) { JournalStore.message(context,true,"History $it") } }
        start()
        tap(R.string.j_chat)
        waitFor("History 31")
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(31)
        waitFor("History 0").assertIsDisplayed()
        runBlocking { JournalStore.message(context,true,"最新提问") }
        waitFor("最新提问").assertIsDisplayed()
        list.performScrollToIndex(32)
        waitFor("History 0").assertIsDisplayed()
        runBlocking {
            JournalStore.message(context,false,"长回复正文。".repeat(500) + "\n\n回答结束",steps=listOf("核对原文"))
        }
        waitFor("回答结束").assertIsDisplayed()
        ui.waitUntil(5000) {
            val axis = list.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
            axis.reverseScrolling && axis.value() == 0f
        }
    }

    @Test fun olderMessagesLoadAtTopWithoutJumpingToLatest() {
        captureScreens = false
        runBlocking { repeat(56) { JournalStore.message(context,true,"Message $it") } }
        val oldest = JournalStore.messages(RecordingDatabase.get(context).readableDatabase, limit = 56).last().id
        start()
        tap(R.string.j_chat)
        waitFor("Message 55").assertIsDisplayed()
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(49)
        waitFor("Message 6").assertIsDisplayed()
        ui.waitUntil(5000) {
            list.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.IndexForKey](oldest) == 55
        }
        waitFor("Message 6").assertIsDisplayed()
        ui.onNodeWithText("Message 55").assertIsNotDisplayed()
        list.performScrollToIndex(55)
        waitFor("Message 0").assertIsDisplayed()
    }

    @Test fun expandingOneAnswerPreservesDraftAndStaysInChat() {
        captureScreens = false
        runBlocking {
            JournalStore.message(context, true, "第一问")
            JournalStore.message(context, false, "第一答", steps = listOf("查看第一条"))
            JournalStore.message(context, true, "第二问")
            JournalStore.message(context, false, "第二答", steps = listOf("查看第二条"))
        }
        start()
        tap(R.string.j_chat)
        waitFor("第二问")
        val all = ui.onAllNodesWithText(appText(R.string.j_process), substring = true)
        all.assertCountEquals(2)
        val first = if (all[0].getUnclippedBoundsInRoot().top < all[1].getUnclippedBoundsInRoot().top) 0 else 1
        all[first].performClick()
        waitFor("查看第一条").assertIsDisplayed()
        ui.onNodeWithText("查看第二条").assertDoesNotExist()
        all[1-first].performClick()
        waitFor("查看第二条")
        all[first].performClick()
        ui.onNodeWithText("查看第一条").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextInput("还没发的草稿")
        icon(R.string.j_search)
        waitFor(appText(R.string.j_search))
        back()
        waitFor("查看第二条")
        ui.onNode(hasSetTextAction()).assertTextContains("还没发的草稿")
        ui.onNodeWithContentDescription(appText(R.string.back)).assertDoesNotExist()
    }

    @Test fun chatAndMessageDetailKeepReferencesOutOfRepliesAndActivity() {
        val title = "周会原始记录"
        val reply = "原型周五交付"
        val step = "核对周会原文"
        runBlocking {
            val id = JournalStore.saveBlock(context, null, System.currentTimeMillis(), EntryDraft(title), null)
            JournalStore.message(context, false, "已保存安排", links = listOf(id))
            JournalStore.message(context, false, reply, links = listOf(id), steps = listOf(step))
        }
        fun checkActivity() {
            waitFor(reply).assertIsDisplayed()
            ui.onNodeWithText(appText(R.string.j_related)).assertDoesNotExist()
            ui.onNodeWithText(appText(R.string.j_process), substring = true).performClick()
            waitFor(step).assertIsDisplayed()
            ui.onNodeWithText(title).assertDoesNotExist()
        }
        start()
        tap(R.string.j_chat)
        waitFor("已保存安排").assertIsDisplayed()
        checkActivity()
        icon(R.string.j_search)
        ui.onNode(hasSetTextAction()).performTextInput("周五")
        ui.onNode(hasSetTextAction()).performImeAction()
        waitFor(reply).performClick()
        waitFor(appText(R.string.j_message))
        checkActivity()
    }

    @Test fun failedDependencyExplainsTheSkippedWriteOnNarrowScreens() {
        val messages = listOf(java.util.Locale.US,java.util.Locale.SIMPLIFIED_CHINESE).map { locale ->
            val config = android.content.res.Configuration(app.resources.configuration).apply { setLocale(locale) }
            app.createConfigurationContext(config).getString(R.string.j_dependency_failed,1)
        }
        Assert.assertNotEquals(messages.first(),messages.last())
        val plan = ChatPlan(1,listOf("A","B"),listOf(ChatPlan.Result.FAILED,ChatPlan.Result.FAILED))
        val reason = mutableStateOf(messages.first())
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density,1.5f)) {
                AdmhTheme {
                    Column(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                        val reply = JournalMessage(2,false,reason.value,emptyList(),emptyList(),1,plan)
                        ChatTaskList(plan,listOf(reply),emptyMap(),null,false,false)
                    }
                }
            }
        }
        ui.onNodeWithText(appText(R.string.j_process)).performClick()
        for (message in messages) {
            ui.runOnIdle { reason.value = message }
            val row = ui.onNodeWithText(message,useUnmergedTree=true)
            row.performScrollTo().assertIsDisplayed()
            Assert.assertFalse(textLayout(row).hasVisualOverflow)
        }
    }

    @Test fun chatReviewAndSteps() {
        runBlocking {
            JournalStore.message(context,true,"ADMH 首页为什么改成日记？")
            JournalStore.message(context,false,"今天和林澈讨论了日记布局。",steps=listOf("读取 ADMH 页面"))
        }
        start()
        tap(R.string.j_chat)
        waitFor("ADMH 首页为什么改成日记？")
        val process = ui.onNodeWithText(appText(R.string.j_process), substring = true, useUnmergedTree = true)
        val left = process.getUnclippedBoundsInRoot().left
        ui.onNodeWithText(appText(R.string.j_process), substring = true).performClick()
        waitFor("读取 ADMH 页面")
        Assert.assertEquals(left, process.getUnclippedBoundsInRoot().left)
        ui.onNodeWithContentDescription(appText(R.string.j_send)).assertIsDisplayed()
        ui.onNodeWithText(appText(R.string.j_process), substring = true).performClick()
        ui.onNodeWithText("读取 ADMH 页面").assertDoesNotExist()
        waitFor("ADMH 首页为什么改成日记？")
        ui.runOnIdle { model.choices=listOf("周五 10:00","自选时间") }
        waitFor("自选时间")
        snap("choices")
        ui.runOnIdle { model.choices=emptyList() }
        proposeEdit("发送日记原型")
        waitFor("发送日记原型")
        snap("proposal",true)
        tap(R.string.cancel)
        Assert.assertTrue(JournalStore.blocks(RecordingDatabase.get(context).readableDatabase).isEmpty())
        ui.onNodeWithContentDescription(appText(R.string.long_term_memory)).assertDoesNotExist()
        icon(R.string.settings)
        waitFor(appText(R.string.long_term_memory))
    }

    @Test fun journalPreferencesUseSettingsNavigationAndExplicitSave() {
        start(true)
        fun openEditor(): SemanticsNodeInteraction {
            setting(R.string.long_term_memory)
            waitFor(appText(R.string.long_term_memory_description))
            ui.onNode(isDialog()).assertDoesNotExist()
            ui.onNodeWithText(appText(R.string.settings_records)).assertDoesNotExist()
            ui.onNodeWithText(appText(R.string.cancel)).assertDoesNotExist()
            val editor = hasContentDescription(appText(R.string.long_term_memory)) and hasSetTextAction()
            ui.waitUntil(5000) { ui.onAllNodes(editor and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            return ui.onNode(editor)
        }

        val editor = openEditor()
        val save = ui.onNodeWithText(appText(R.string.save))
        save.assertIsNotEnabled()
        editor.performTextReplacement("临时草稿")
        back()
        waitFor(appText(R.string.settings_records))
        Assert.assertEquals("", ConversationMemory.read(context).text)

        val next = openEditor()
        next.assertTextContains("").performTextReplacement("字".repeat(ConversationMemory.MAX_LENGTH + 1))
        save.assertIsNotEnabled()
        val preference = "优先保留产品讨论里的决定和待办，跳过例行进度同步。"
        next.performTextReplacement(preference)
        snap("preferences")
        save.assertIsDisplayed().assertIsEnabled().performClick()
        waitFor(appText(R.string.settings_records))
        Assert.assertEquals(preference, ConversationMemory.read(context).text)
        openEditor().assertTextContains(preference)
        back()
    }

    private fun setting(id:Int) = waitFor(appText(id)).performScrollTo().performClick()
    @Test fun highlightedWordsSupportSearchColorEditsAndDeletion() {
        HighlightVocabulary.save(context, linkedMapOf("ADMH" to "RED","林檎" to "GREEN"))
        start(true)
        setting(R.string.highlight_vocabulary)
        waitFor("林檎")
        ui.onAllNodes(isSelectable()).assertCountEquals(0)
        ui.onNode(hasSetTextAction()).performTextInput("林")
        ui.onNodeWithText("ADMH").assertDoesNotExist()
        icon(R.string.j_close_search)
        ui.onNode(hasSetTextAction()).assertTextContains("")
        fun editor() = ui.onAllNodes(hasSetTextAction()).onLast()
        tap(R.string.highlight_vocabulary_add)
        editor().performTextReplacement("admh")
        waitFor(appText(R.string.highlight_vocabulary_duplicate))
        editor().performTextReplacement("Android\nStudio")
        icon(R.string.highlight_blue)
        waitFor(appText(R.string.save)).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("Android Studio")
        Assert.assertEquals("BLUE",HighlightVocabulary.load(context)["Android Studio"])
        snap("highlight-words")
        val search = ui.onNode(hasSetTextAction())
        search.performTextInput("Android")
        waitFor("Android Studio").performClick()
        editor().performTextReplacement("Android 开发")
        editor().performImeAction()
        waitFor("Android 开发").performClick()
        waitFor(appText(R.string.delete)).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.waitUntil(5000) { HighlightVocabulary.load(context).size == 2 }
        waitFor(appText(R.string.highlight_vocabulary_no_results))
        search.assertTextContains("Android")
        Assert.assertEquals(mapOf("ADMH" to "RED","林檎" to "GREEN"),HighlightVocabulary.load(context))
    }

    @Test fun settingsAndSubpages() {
        for((purpose,total) in listOf("background:organize_journal" to 6240,"background:answer_journal" to 4160,"background:summarize_journal" to 2080)) {
            com.locusable.admh.data.TokenUsageStore.record(context,org.json.JSONObject().put("at",System.currentTimeMillis())
                .put("purpose",purpose).put("totalTokens",total))
        }
        start(true)
        waitFor(appText(R.string.settings_records))
        val recordingOptions = listOf(R.string.j_resume, R.string.j_retain, R.string.j_record_location,
            R.string.filter_low_information, R.string.show_audio_tags)
        val destinations = listOf(
            R.string.settings_section_recording to R.string.j_resume,
            R.string.speakers to R.string.speaker_recognition,
            R.string.highlight_vocabulary to R.string.highlight_vocabulary_hint,
            R.string.chat_settings to R.string.clear_chat_history,
            R.string.models to R.string.speech_model,
            R.string.token_usage to R.string.token_usage,
            R.string.settings_section_appearance to R.string.language,
            R.string.permissions to R.string.notification_permission,
            R.string.about to R.string.update_check,
        )
        for (entry in destinations.map { it.first } + R.string.long_term_memory) {
            ui.onAllNodesWithText(appText(entry)).assertCountEquals(1)
            ui.onNodeWithText(appText(entry)).assertHasClickAction()
        }
        ui.onAllNodes(isToggleable()).assertCountEquals(0)
        snap("settings")
        for ((id,child) in destinations) {
            setting(id)
            waitFor(appText(child))
            if(id==R.string.token_usage) waitFor(com.locusable.admh.domain.usage.compactTokenCount(12480L, AppLanguage.locale()))
            snap(app.resources.getResourceEntryName(id))
            if (id == R.string.permissions) assertPermissionGroups()
            if (id == R.string.settings_section_recording) {
                ui.onAllNodes(isToggleable()).assertCountEquals(recordingOptions.size)
                for (option in recordingOptions) {
                    ui.onNode(hasText(appText(option)) and isToggleable()).performScrollTo().assertIsDisplayed()
                }
                for (status in listOf("全天记录", appText(R.string.capture_on_status), appText(R.string.capture_off_status),
                    appText(R.string.j_continue_record), appText(R.string.j_stop_record))) {
                    ui.onNodeWithText(status).assertDoesNotExist()
                }
            }
            if (id == R.string.chat_settings) {
                ui.onNode(hasText(appText(R.string.chat_haptics)) and isToggleable()).assertExists()
                ui.onNodeWithText(appText(R.string.j_danger)).assertExists()
                ui.onAllNodes(isToggleable()).assertCountEquals(2)
                val option = ui.onNodeWithText(appText(R.string.j_auto_apply))
                option.assertIsOff().performClick()
                waitFor(appText(R.string.j_auto_apply_confirm))
                Assert.assertFalse(JournalPermissions.autoApplyDangerous(context))
                snap("danger-confirm", true)
                tap(R.string.cancel)
                option.assertIsOff().performClick()
                waitFor(appText(R.string.j_auto_apply_enable)).performClick()
                option.assertIsOn()
                Assert.assertTrue(JournalPermissions.autoApplyDangerous(context))
                option.performClick().assertIsOff()
                Assert.assertFalse(JournalPermissions.autoApplyDangerous(context))
                setting(R.string.clear_chat_history)
                waitFor(appText(R.string.clear_chat_history_confirm))
                snap("clear-confirm",true)
                tap(R.string.cancel)
            }
            if (id == R.string.settings_section_appearance) {
                ui.onAllNodes(isSelected()).assertCountEquals(1)
                setting(R.string.language)
                waitFor("简体中文")
                ui.onAllNodes(isSelected() and hasAnyAncestor(isDialog())).assertCountEquals(1)
                tap(R.string.cancel)
                waitFor(appText(R.string.theme_mode))
            }
            if (id == R.string.speakers) {
                ui.onAllNodesWithText(appText(R.string.speaker_recognition)).assertCountEquals(1)
                ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
            }
            if (id == R.string.models) {
                for (sub in listOf(R.string.general_model,R.string.speech_model,R.string.speaker_model,R.string.embedding_model)) {
                    setting(sub)
                    ui.waitForIdle()
                    snap(app.resources.getResourceEntryName(sub))
                    if(sub==R.string.general_model) ui.onNodeWithText(appText(R.string.model_config_failed)).assertDoesNotExist()
                    if(sub in listOf(R.string.embedding_model,R.string.speech_model,R.string.speaker_model)) {
                        ui.onNodeWithText(appText(R.string.update_check)).assertDoesNotExist()
                    }
                    if(sub==R.string.embedding_model) waitFor(appText(R.string.j_rebuild))
                    if (sub == R.string.speaker_model) ui.onNodeWithText(appText(R.string.speaker_recognition)).assertDoesNotExist()
                    if (sub == R.string.speech_model) ui.onNodeWithText(appText(R.string.highlight_vocabulary)).assertDoesNotExist()
                    back()
                    waitFor(appText(child))
                }
            }
            back()
            waitFor(appText(R.string.j_common))
        }
    }
}
