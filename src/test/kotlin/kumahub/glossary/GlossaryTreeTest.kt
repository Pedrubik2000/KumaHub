package kumahub.glossary

import kumahub.glossary.GlossaryTree.Box
import kumahub.glossary.GlossaryTree.Break
import kumahub.glossary.GlossaryTree.Img
import kumahub.glossary.GlossaryTree.ListBlock
import kumahub.glossary.GlossaryTree.Para
import kumahub.glossary.GlossaryTree.Table
import kumahub.glossary.GlossaryTree.Tag
import kumahub.glossary.GlossaryTree.Text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlossaryTreeTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResource("kumahub/gloss/$name.json")!!.readText()

    @Test fun jitendexSenseGroupsKeepTheirMarkersTagsAndRoles() {
        val tree = GlossaryTree.parse(fixture("jitendex-garaaki"))
        val groups = tree.first() as ListBlock
        assertEquals("sense-groups", groups.role)
        assertEquals(listOf("①", "②"), groups.items.take(2).map { it.marker })
        val first = groups.items[0].blocks.single() as Box
        assertEquals("sense-group", first.role)
        val tags = (first.blocks[0] as Para).inlines.filterIsInstance<Tag>()
        assertEquals(listOf("no-adj", "na-adj"), tags.map { it.text })
        assertEquals("adj-no", tags[0].code)
        val sense = first.blocks.filterIsInstance<Box>().first { it.role == "sense" }
        val glossary = sense.blocks.single() as ListBlock
        assertEquals("glossary", glossary.role)
        assertEquals(listOf("almost completely empty", "virtually empty"), glossary.items.map { (it.blocks.single() as Para).text })
    }

    @Test fun everyFixtureParsesToSomethingWithText() {
        for (f in listOf("jitendex-garaaki", "jitendex-shinrigakusha", "jmdict-es-goudou", "sankoku-es-shimeru", "sankoku-es-shimeru2")) {
            val tree = GlossaryTree.parse(fixture(f))
            assertTrue(f, tree.isNotEmpty())
            assertTrue(f, texts(tree).joinToString("").any(Char::isLetter))
        }
    }

    @Test fun rubyBecomesOneTextWithItsReading() {
        val raw = """[{"type":"structured-content","content":{"tag":"ruby","content":["漢字",{"tag":"rp","content":"("},{"tag":"rt","content":"かんじ"},{"tag":"rp","content":")"}]}}]"""
        assertEquals(listOf(Text("漢字", reading = "かんじ")), (GlossaryTree.parse(raw).single() as Para).inlines)
    }

    @Test fun tableRowsCellsAndHeaders() {
        val raw = """[{"type":"structured-content","content":{"tag":"table","data":{"content":"forms"},"content":[
            {"tag":"thead","content":{"tag":"tr","content":[{"tag":"th","content":"a"},{"tag":"th","colSpan":2,"content":"b"}]}},
            {"tag":"tbody","content":{"tag":"tr","content":[{"tag":"td","content":"1"},{"tag":"td","content":"2"}]}}]}}]"""
        val t = GlossaryTree.parse(raw).single() as Table
        assertEquals("forms", t.role)
        assertEquals(2, t.rows.size)
        assertTrue(t.rows[0][0].header && t.rows[0][1].colSpan == 2)
        assertEquals(Text("a", bold = true), (t.rows[0][0].blocks.single() as Para).inlines.single())
        assertEquals("2", (t.rows[1][1].blocks.single() as Para).text)
    }

    @Test fun detailsFoldWithItsSummary() {
        val raw = """[{"type":"structured-content","content":{"tag":"details","data":{"content":"extra"},"content":[{"tag":"summary","content":"More"},{"tag":"div","content":"hidden text"}]}}]"""
        val b = GlossaryTree.parse(raw).single() as Box
        assertEquals("More", b.summary!!.text)
        assertEquals(false, b.open)
        assertEquals("hidden text", (b.blocks.single() as Para).text)
    }

    @Test fun styleBreaksImagesAndHiddenParts() {
        val raw = """[{"type":"structured-content","content":[
            {"tag":"span","style":{"fontWeight":"bold","textDecorationLine":"line-through","color":"red"},"content":"x"},
            {"tag":"br"},"y\nz",
            {"tag":"span","style":{"display":"none"},"content":"secret"},
            {"tag":"img","path":"img/a.png","width":1,"height":1,"sizeUnits":"em","title":"漢"}]}]"""
        val p = GlossaryTree.parse(raw).single() as Para
        assertEquals(Text("x", bold = true, strike = true, color = "red"), p.inlines[0])
        assertEquals(Break, p.inlines[1])
        assertEquals(listOf(Text("y"), Break, Text("z")), p.inlines.subList(2, 5))
        assertEquals(Img("img/a.png", 1.0, 1.0, em = true, title = "漢"), p.inlines.last())
        assertTrue("secret" !in p.text)
    }

    @Test fun severalItemsAreAnOrderedListAndFormOfLinks() {
        val t = GlossaryTree.parse("""["to eat", ["食べる", ["past"]]]""")
        val l = t.single() as ListBlock
        assertTrue(l.ordered)
        val formOf = (l.items[1].blocks.single() as Para).inlines
        assertEquals(Text("past of "), formOf[0])
        assertEquals(Text("食べる", link = "食べる"), formOf[1])
    }

    @Test fun aHugeEntryIsCutWithAnEllipsis() {
        val raw = "[" + (1..400).joinToString(",") { "\"" + "x".repeat(100) + "\"" } + "]"
        val t = GlossaryTree.parse(raw)
        assertEquals("…", (t.last() as Para).text)
        assertTrue(texts(t).sumOf { it.length } <= GlossaryNodes.MAX_CHARS + 1)
    }

    @Test fun aDetailsWithoutTitleIsOpen() {
        val raw = """[{"type":"structured-content","content":{"tag":"details","content":[{"tag":"div","content":"body"}]}}]"""
        val b = GlossaryTree.parse(raw).single() as Box
        assertEquals(null, b.summary)
        assertTrue(b.open)
    }

    @Test fun sensesAndFirstMeaning() {
        assertEquals(2, GlossaryTree.senses(GlossaryTree.parse(fixture("jitendex-garaaki"))))
        assertEquals(1, GlossaryTree.senses(GlossaryTree.parse(fixture("jitendex-shinrigakusha"))))
        assertEquals(3, GlossaryTree.senses(GlossaryTree.parse("""["a", "b", "c"]""")))
        assertEquals(1, GlossaryTree.senses(GlossaryTree.parse("just text")))
        assertEquals("psychologist", GlossaryTree.firstMeaning(fixture("jitendex-shinrigakusha")))
    }

    @Test fun plainTextThatIsNotJson() {
        assertEquals("just text", (GlossaryTree.parse("just text").single() as Para).text)
    }

    private fun texts(bs: List<GlossaryTree.Block>): List<String> = bs.flatMap { b ->
        when (b) {
            is Para -> listOf(b.text)
            is Box -> listOfNotNull(b.summary?.text) + texts(b.blocks)
            is ListBlock -> b.items.flatMap { texts(it.blocks) }
            is Table -> b.rows.flatten().flatMap { texts(it.blocks) }
        }
    }
}
