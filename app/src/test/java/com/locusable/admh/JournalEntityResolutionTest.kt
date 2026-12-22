package com.locusable.admh

import com.locusable.admh.application.memory.*
import com.locusable.admh.data.memory.*
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.tools.JsonSchema
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JournalEntityResolutionTest {
    private val actor = JournalPage("p","彼得·帕克","纽约",aliases=listOf("蜘蛛侠"))
    private val film = JournalPage("w","蜘蛛侠3","电影")
    private val director = JournalPage("d","保罗·范霍文","导演")
    private val catalog = EntityCatalog(listOf(actor,film,director,JournalPage("f","冯德莱恩","欧盟委员会"),
        JournalPage("l","Luna","项目",aliases=listOf("露娜"))))

    @Test fun searchDistinguishesExactAliasesShortFormsAndSimilarSpellings() {
        assertEquals(actor,catalog.exact("蜘蛛侠"))
        assertEquals(film,catalog.candidates("蜘蛛侠3").first())
        assertEquals("f",catalog.candidates("彭德莱恩").first().id)
        assertEquals(director,catalog.candidates("保罗范霍文").first())
        assertEquals(director,catalog.candidates("保罗").first())
        assertNull(catalog.exact("保罗"))
        assertFalse(closeSpelling("蜘蛛侠","蜘蛛侠3"))
        assertFalse(closeSpelling("项目甲","项目乙方"))
        assertFalse(closeSpelling("克里斯颠贝尔","克里斯蒂安·贝尔"))
        assertFalse(catalog.grounded("蜘蛛侠","今天看蜘蛛侠3"))
        assertTrue(catalog.grounded("蜘蛛侠","蜘蛛侠3里的蜘蛛侠"))
        assertFalse(catalog.grounded("娜","正在聊露 娜"))
        assertFalse(catalog.grounded("Ann","JoAnn"))
        assertTrue(catalog.grounded("露娜","正在聊露 娜"))
        assertTrue(catalog.ambiguous("彭德莱恩"))
        assertTrue(catalog.ambiguous("保罗"))
        assertFalse(catalog.ambiguous("小林"))
    }

    @Test fun ambiguousCreationRequiresVisibleCandidatesWithoutAnotherCall() {
        val create = EntityDecision("彭德莱恩","彭德莱恩","",setOf("s"),true)
        val drafts = listOf(EntryDraft("发言",entities=listOf(create)))
        fun resolved(visible: List<JournalPage>) =
            EntityLookup(catalog,visible).resolve(drafts).single().entities.single()
        assertEquals(create.copy(name="",addAlias=false),resolved(emptyList()))
        assertEquals(create,resolved(catalog.pages))
    }

    @Test fun correctionBindsOnlyItsSourceAndUsesCanonicalDescription() {
        val rows = listOf(MemorySegment("s","room",1,2,"今天谈到欧盟的彭德莱恩"),
            MemorySegment("other","room",3,4,"明天再谈"))
        val d = EntityDecision("彭德莱恩","冯德莱恩","f",setOf("s"),true)
        val item = d.json()
        val block = JSONObject("""{"title":"冯德莱恩","body":"","merge_into":"","related":[],"kind":"note","category_ids":[],
            "pages":[],"people":["彭德莱恩"],"sources":["s"]}""").put("entities",JSONArray().put(item))
        val output = JSONObject("""{"page_descriptions":[{"id":"f","name":"冯德莱恩","description":"欧盟"}]}""")
            .put("events",JSONArray().put(JSONObject().put("topics",JSONArray().put(block))))
        fun parse() = JournalAgent.parse(output,rows,catalog.pages)
        assertEquals(listOf(d),parse().single().entities)
        assertEquals(mapOf("冯德莱恩" to "欧盟"),JournalAgent.parsePageDescriptions(output,rows,parse(),catalog.pages))
        item.put("page_id","d")
        assertThrows(IllegalArgumentException::class.java) { parse() }
        item.put("page_id","f").put("sources",JSONArray().put("other"))
        assertThrows(IllegalArgumentException::class.java) { parse() }
        item.put("sources",JSONArray().put("s")).put("mention","无关人名")
        assertThrows(IllegalArgumentException::class.java) { parse() }
        item.put("mention","彭德莱恩").put("action","create").put("page_id","").put("canonical_name","随便一个人")
        assertThrows(IllegalArgumentException::class.java) { parse() }
    }

    @Test fun correctionsAreExplicitAndExistingEntitiesNeedOnlyTheirId() {
        val rows = listOf(MemorySegment("s","room",1,2,"这部电影的导演是保罗范火文"))
        val decision = JSONObject("""{"mention":"保罗范火文","action":"correct","canonical_name":"保罗·范霍文","sources":["s"]}""")
        val topic = JSONObject("""{"title":"电影导演","body":"","merge_into":"","related":[],"kind":"note",
            "pages":[],"people":[],"sources":["s"]}""").put("entities",JSONArray().put(decision))
        val result = JSONObject().put("events",JSONArray().put(JSONObject().put("topics",JSONArray().put(topic))))
            .put("page_descriptions",JSONArray())
        fun parse(pages: List<JournalPage>): List<EntryDraft> {
            JsonSchema.validate("organize_journal",JournalSubmission.organizationSchema(),result,"args")
            return JournalAgent.parse(result,rows,pages)
        }
        assertEquals(director.name,parse(emptyList()).single().entities.single().name)
        decision.put("action","create")
        assertThrows(IllegalArgumentException::class.java) { parse(emptyList()) }
        decision.put("action","reuse").put("page_id",director.id).remove("canonical_name")
        result.getJSONArray("page_descriptions").put(JSONObject().put("id",director.id).put("description","电影导演"))
        val drafts = parse(catalog.pages)
        assertEquals(director.name,drafts.single().entities.single().name)
        assertEquals(mapOf(director.name to "电影导演"),JournalAgent.parsePageDescriptions(result,rows,drafts,catalog.pages))
    }

    @Test fun decisionsCannotDisagreeAboutOneSource() {
        val lookup = EntityLookup(EntityCatalog(emptyList()),emptyList())
        val corrected = EntityDecision("刀梦空间","盗梦空间","",setOf("a"),false)
        fun resolve(other: EntityDecision) = lookup.resolve(listOf(
            EntryDraft("电影",entities=listOf(corrected)),EntryDraft("讨论",entities=listOf(other))))
        assertThrows(IllegalArgumentException::class.java) { resolve(corrected.copy(name="")) }
        assertEquals(2,resolve(corrected.copy(name="",sources=setOf("b"))).size)
    }
}
