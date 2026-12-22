package com.locusable.admh

import com.locusable.admh.application.memory.JournalAgent
import com.locusable.admh.application.memory.JournalSkills
import com.locusable.admh.application.memory.JournalSubmission
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.application.memory.SearchWindow
import com.locusable.admh.data.memory.*
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.ui.memory.shouldAutoApply
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JournalToolsTest {
    private val answer = JournalAgent.Answer("修改", emptyList(), autoApplyAllowed = true)

    @Test fun plainAnswersAndChoicesAreNeverApplied() {
        assertFalse(answer.shouldAutoApply(true, true))
        assertFalse(answer.copy(choices = listOf("周一", "周二")).shouldAutoApply(true, true))
    }

    @Test fun newNotesRespectTheModeAtSendAndExecution() {
        val note = answer.copy(confirmation = JournalProposal("记录","",newNoteText="钥匙在书房") { _, _ -> })
        assertTrue(note.shouldAutoApply(false, false))
        assertTrue(note.shouldAutoApply(true, true))
        assertFalse(note.shouldAutoApply(false, true))
        assertFalse(note.shouldAutoApply(true, false))
        assertFalse(note.copy(autoApplyAllowed = false).shouldAutoApply(true, true))
        assertFalse(note.copy(choices = listOf("书房", "客厅")).shouldAutoApply(true, true))
    }

    @Test fun preparedChangesNeedBothPermissionAndAnAuthorizedPlan() {
        val plan = JournalProposal("修改", "") { _, _ -> }
        val edit = answer.copy(confirmation = plan)
        assertTrue(edit.shouldAutoApply(true, true))
        assertFalse(edit.shouldAutoApply(false, true))
        assertFalse(edit.shouldAutoApply(true, false))
        assertFalse(edit.copy(autoApplyAllowed = false).shouldAutoApply(true, true))
    }

    @Test fun aCommitmentNeedsOneMatchedSelfUtteranceInItsOwnEvidence() {
        val self = MemorySegment("a","room",1,2,"这部分我负责",com.locusable.admh.speaker.SpeakerMatch("self","matched",1f),
            speakerIsSelf=true)
        val rows = listOf(self, self.copy(id="b",text="周五前发给大家"),self.copy(id="other",speakerIsSelf=false),
            self.copy(id="unknown",text="周五前发给大家",speaker=self.speaker.copy(status="unidentified"),speakerIsSelf=false),
            self.copy(id="overlap",speaker=self.speaker.copy(status="overlap")),self.copy(id="outside"))
        val result = JSONObject("""{"events":[{"topics":[{"title":"周五前发材料","merge_into":"","related":[],"body":"",
            "kind":"todo","pages":[],"sources":["a","b","other","unknown","overlap"],"people":[]}]}],"page_descriptions":[]}""")
        val topic = result.getJSONArray("events").getJSONObject(0).getJSONArray("topics").getJSONObject(0)
        fun kind(vararg ids: String): String {
            topic.put("commitment_sources",JSONArray(ids.toList()))
            JsonSchema.validate("organize_journal",JournalSubmission.organizationSchema(),result,"args")
            return JournalAgent.parse(result,rows,emptyList()).single().kind
        }
        assertEquals("note",JournalAgent.parse(result,rows,emptyList()).single().kind)
        assertEquals("todo",kind("a","b"))
        assertEquals("todo",kind("a","unknown"))
        assertEquals("todo",kind("overlap","a"))
        assertEquals("todo",kind("a","other"))
        assertEquals("note",kind("unknown"))
        assertEquals("note",kind("other","unknown","overlap"))
        assertEquals("note",kind("a","outside"))
    }

    @Test fun namedRequestIsAMentionEvenWithoutAPageDescriptionOrSpeakerMatch() {
        val rows = listOf(MemorySegment("s","room",1000,1200,"小 林，帮忙看下原型"),
            MemorySegment("other","room",2100,2400,"明天找老王"))
        val result = JSONObject("""{"events":[{"topics":[{"title":"原型检查","merge_into":"","related":[],"body":"请小林检查原型","kind":"note",
            "pages":[],"sources":["s"],"category_ids":[],"people":["小林","老王","同事"]}]}],"page_descriptions":[]}""")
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
