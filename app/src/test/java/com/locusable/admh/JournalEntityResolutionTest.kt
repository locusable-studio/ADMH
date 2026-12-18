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

    @Test fun newAmbiguousNamesRequireAnExplicitDecisionAndVisibleCandidate() {
        val lookup = EntityLookup(catalog,emptyList())
        val name = "彭德莱恩"
        assertThrows(IllegalArgumentException::class.java) { lookup.checkNew(listOf(name),emptyList()) }
        val create = EntityDecision(name,name,"",setOf("s"),false)
        assertThrows(IllegalArgumentException::class.java) { lookup.checkNew(listOf(name),listOf(create)) }
        EntityLookup(catalog,catalog.pages).checkNew(listOf(name),listOf(create))
        lookup.checkNew(listOf(name),listOf(create.copy(name="")))
        lookup.checkNew(listOf("小林","露娜","LUNA"),emptyList())
    }

    @Test fun correctionBindsOnlyItsSourceAndUsesCanonicalDescription() {
        val rows = listOf(MemorySegment("s","room",1,2,"今天谈到欧盟的彭德莱恩"),
            MemorySegment("other","room",3,4,"明天再谈"))
        val d = EntityDecision("彭德莱恩","冯德莱恩","f",setOf("s"),true)
        val item = d.json()
        val block = JSONObject("""{"title":"冯德莱恩","body":"","kind":"note","parent":-1,
            "pages":[],"people":["彭德莱恩"],"sources":["s"]}""").put("entities",JSONArray().put(item))
        val output = JSONObject("""{"page_descriptions":[{"id":"f","name":"冯德莱恩","description":"欧盟"}]}""")
            .put("blocks",JSONArray().put(block))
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

    @Test fun similarBatchNamesNeedReviewAndDecisionsCannotDisagreeAboutOneSource() {
        val lookup = EntityLookup(EntityCatalog(emptyList()),emptyList())
        val names = listOf("刀梦空间","盗梦空间")
        assertThrows(IllegalArgumentException::class.java) { lookup.checkNew(names,emptyList()) }
        lookup.checkNew(names,emptyList())
        val corrected = EntityDecision(names[0],names[1],"",setOf("a"),false)
        lookup.checkNew(names,listOf(corrected))
        assertThrows(IllegalArgumentException::class.java) {
            lookup.checkNew(names,listOf(corrected,corrected.copy(name="")))
        }
        lookup.checkNew(names,listOf(corrected,corrected.copy(name="",sources=setOf("b"))))
    }

    @Test fun reviewChecksSourceOwnershipAndEvidenceEvenAcrossParts() = runBlocking {
        val rows = listOf(MemorySegment("a","s",1,2,"提到项目"),MemorySegment("b","s",3,4,"保罗到了"))
        val root = JournalBlock("root",1,"note","事件","",null,emptySet(),false,1)
        val snapshot = ReviewSnapshot(listOf(ReviewRange("root",1,4,1,4)),listOf(root),
            mapOf("root" to setOf("a","b")),rows)
        val lookup = EntityLookup(catalog,catalog.pages)
        val entry = JSONObject("""{"title":"事件","roots":[0],"body":"","people":["保罗"],"topics":[]}""")
        val decision = EntityDecision("保罗","","",setOf("b"),false)
        entry.put("entities",JSONArray().put(decision.json()))
        val args = JSONObject().put("events",JSONArray().put(entry))
        val early = EventReview.tool(snapshot,1,lookup)
        val full = EventReview.tool(snapshot,2,lookup)
        assertEquals(early.schema.toString(),full.schema.toString())
        JsonSchema.validate(full.id,full.schema,args,"arguments")
        assertTrue(runCatching { early.prepare(args) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(decision,full.prepare(args).single().entities.single())
        val other = snapshot.copy(sources=mapOf("root" to setOf("a")))
        assertTrue(runCatching { EventReview.tool(other,2,lookup).prepare(args) }.isFailure)
    }
}
