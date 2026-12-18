package com.locusable.admh

import com.locusable.admh.application.memory.JournalAgent
import com.locusable.admh.application.memory.JournalSkills
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.application.memory.SearchWindow
import com.locusable.admh.data.memory.*
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.ui.memory.shouldAutoApply
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JournalToolsTest {
    @Test fun historyMarksDeletionsAndBulkEditsAsDangerous() {
        val first = JournalBlock("first", 1L, "note", "初稿", "", null, emptySet(), false, 0)
        val second = first.copy(id = "second")
        val rename = JournalChange(first, "修改稿")
        assertFalse(emptyList<JournalChange>().isDangerous)
        assertFalse(listOf(rename).isDangerous)
        assertTrue(listOf(JournalChange(first, null)).isDangerous)
        assertTrue(listOf(rename, JournalChange(second, "发布稿")).isDangerous)
        assertTrue(listOf(rename, JournalChange(second, null)).isDangerous)
    }

    private val answer = JournalAgent.Answer("准备修改", emptyList(), "", null, emptyList(), emptyList())

    @Test fun oneSwitchCoversFullAndPartialJournalEditsAtSendAndExecution() {
        val entry = JournalBlock("first", 1L, "note", "初稿", "请小林确认", null, emptySet(), false, 0)
        val rename = JournalChange(entry, "终稿")
        val title = JournalReplacement("title", "初", "终")
        val body = JournalReplacement("body", "小林", "小琳")
        for (edit in listOf(
            answer.copy(target = entry, proposal = "终稿"),
            answer.copy(changes = listOf(rename)),
            answer.copy(changes = listOf(JournalChange.replace(entry, listOf(title)))),
            answer.copy(changes = listOf(JournalChange.replace(entry, listOf(body)))),
            answer.copy(changes = listOf(JournalChange.replace(entry, listOf(title, body)))),
            answer.copy(changes = listOf(JournalChange(entry, null))),
            answer.copy(changes = listOf(rename, JournalChange(entry.copy(id = "second"), "新标题"))),
        )) {
            assertTrue(edit.shouldAutoApply(true, true))
            assertFalse(edit.shouldAutoApply(false, true))
            assertFalse(edit.shouldAutoApply(true, false))
            assertFalse(edit.shouldAutoApply(false, false))
        }
        assertFalse(answer.shouldAutoApply(true, true))
        assertFalse(answer.copy(choices = listOf("周一", "周二")).shouldAutoApply(true, true))
        assertFalse(answer.copy(proposal = "新笔记").shouldAutoApply(true, true))
    }

    @Test fun autoApplyCoversIndividualEntityChangesAndUndoButKeepsSettingsSeparate() {
        fun checkScope(scope: ChangeScope, expected: Boolean) {
            val plan = JournalProposal("修改", "", scope) {}
            val undo = JournalHistory.undo(ChangeRecord(1, 1, "修改", false, false, scope), "撤销")
            for (action in listOf(plan, undo)) {
                val edit = answer.copy(confirmation = action)
                assertEquals(expected, edit.shouldAutoApply(true, true))
                assertFalse(edit.shouldAutoApply(false, true))
                assertFalse(edit.shouldAutoApply(true, false))
            }
        }
        checkScope(ChangeScope(pages = setOf("p"), renameNames = setOf("小林", "林澈")), true)
        checkScope(ChangeScope(aliasOwner = "p", aliasName = "小林"), true)
        checkScope(ChangeScope(linkBlocks = setOf("b")), true)
        checkScope(ChangeScope(blocks = setOf("b")), true)
        checkScope(ChangeScope(preference = true), false)
        checkScope(ChangeScope(vocabulary = "custom", words = setOf("小林")), false)
    }

    @Test fun namedRequestIsAMentionEvenWithoutAPageDescriptionOrSpeakerMatch() {
        val rows = listOf(MemorySegment("s","room",1000,1200,"小 林，帮忙看下原型"),
            MemorySegment("other","room",2100,2400,"明天找老王"))
        val result = JSONObject("""{"blocks":[{"title":"原型检查","body":"请小林检查原型","kind":"note",
            "pages":[],"sources":["s"],"parent":-1,"people":["小林","老王","同事"]}],"page_descriptions":[]}""")
        val drafts = JournalAgent.parse(result,rows,emptyList())
        assertEquals("note",drafts.single().kind)
        assertEquals(setOf("小林"),groundedEntities(drafts.single().people,listOf(rows.first().text)))
        assertTrue(JournalAgent.parsePageDescriptions(result,rows,drafts,emptyList()).isEmpty())
        result.getJSONArray("page_descriptions").put(JSONObject("""{"id":"","name":"小 林","description":"被请来检查原型"}"""))
        assertEquals(mapOf("小林" to "被请来检查原型"),JournalAgent.parsePageDescriptions(result,rows,drafts,emptyList()))
    }

    @Test fun entityMatchRejectsPronounsUnrelatedNamesAndPartialLatinWords() {
        val candidates = listOf("小林","小 林","我们","他","同事","Mia","mia","Ann","小江")
        assertEquals(setOf("小林","Mia"),groundedEntities(candidates,listOf("我们让小林和MIA联系Annie")))
        assertFalse(mentionsEntity("小\n林","小林"))
        assertFalse(mentionsEntity("JoAnn","Ann"))
        assertTrue(mentionsEntity("安排行程给Ann。","Ann"))
    }

    @Test fun ordinalAndPagingAreMutuallyExclusive() {
        val args = JSONObject().put("position",3).put("order","asc")
        val schema = SearchWindow.schema(JsonSchema.obj())
        JsonSchema.validate("search_journal",schema,args,"args")
        assertEquals(SearchWindow(2,1,true),SearchWindow.from(args))
        assertEquals(SearchWindow(0,10,false),SearchWindow.from(JSONObject()))
        assertEquals(SearchWindow(9,1,false),SearchWindow.from(JSONObject().put("position",10)))
        assertThrows(IllegalArgumentException::class.java) { SearchWindow.from(args.put("offset",2)) }
        assertThrows(IllegalArgumentException::class.java) { SearchWindow.from(JSONObject().put("position",0)) }
    }

    @Test fun mentionExcerptsCarryContextAndRespectBoundaries() {
        val text = "前文".repeat(200) + "请小　林检查" + "后文".repeat(200)
        val excerpt = requireNotNull(mentionExcerpt(text,listOf("小林")))
        assertTrue(excerpt.contains("请小林检查"))
        assertTrue(excerpt.length < 150)
        assertNull(mentionExcerpt("小\n林",listOf("小林")))
        assertNull(mentionExcerpt("和Annie核实",listOf("Ann")))
        assertFalse(com.locusable.admh.application.memory.directNoteRequest("我们增加 小林 的实体和关联"))
    }

    @Test fun lexicalAndSemanticEvidenceCombineWithoutDuplicatingHits() {
        assertEquals(listOf("both","exact","similar"),JournalVectors.fuse(listOf("exact","both"),listOf("similar","both")))
        assertEquals(listOf("b","a"),JournalVectors.fuse(listOf("b","a"),emptyList()))
        assertEquals(listOf("a"),JournalVectors.fuse(emptyList(),listOf("a")))
    }

    @Test fun eventSplitConservesEveryChildAndDirectSourceExactlyOnce() {
        val a = EventGroup("排期","确定周五交付",listOf("c"),listOf("x"))
        val b = EventGroup("报价","待核价",emptyList(),listOf("y"))
        fun validate(second: EventGroup) = validateGroups(listOf(a,second),setOf("c"),setOf("x","y"))
        validate(b)
        for (bad in listOf(b.copy(sources=emptyList()),b.copy(sources=listOf("x","y")),
            b.copy(children=listOf("c")),b.copy(sources=listOf("z")),b.copy(title=" "))) {
            assertThrows(IllegalArgumentException::class.java) { validate(bad) }
        }
    }

    @Test fun historyScopeRoundTripsOnlyAffectedIdsAndTerms() {
        val scope = ChangeScope(setOf("a","b"),setOf("p"),vocabulary="custom",words=setOf("设计组","开发组"))
        assertEquals(scope,ChangeScope.decode(scope.encode()))
        val links = ChangeScope(linkBlocks=setOf("entry","child"),pages=setOf("new"))
        assertEquals(links,ChangeScope.decode(links.encode()))
        val alias = ChangeScope(aliasOwner="person",aliasName="小林")
        assertEquals(alias,ChangeScope.decode(alias.encode()))
        val rename = ChangeScope(pages=setOf("person"),renameNames=setOf("小林","林澈"))
        assertEquals(rename,ChangeScope.decode(rename.encode()))
        val previous = JSONObject(links.encode()).apply { remove("alias_owner"); remove("alias_name"); remove("rename_names") }
        assertEquals(links,ChangeScope.decode(previous.toString()))
        assertEquals(ChangeScope(preference=true),ChangeScope.decode(ChangeScope(preference=true).encode()))
    }

    @Test fun correctionsAreDiscoverableViaSkillCatalog() {
        val catalog = JournalSkills.tool({ it }) {}.description
        assertTrue(catalog.contains("organize_events"))
        assertTrue(catalog.contains("entity_correction"))
        assertTrue(catalog.contains("link_by_name"))
    }
}
