package kumahub.glossary

import org.junit.Assert.assertEquals
import org.junit.Test

class GlossaryMeaningLinesTest {
    private fun lines(name: String) = GlossaryNodes.meaningLines(GlossaryNodes.build(javaClass.classLoader!!.getResource("kumahub/gloss/$name.json")!!.readText()))

    @Test fun jmdictSpanishHasNoNumberOfItsOwn() = assertEquals(listOf("conjunto", "unión", "asociación", "agrupación"), lines("jmdict-es-goudou"))

    @Test fun jitendexHasNoTagOnlyLineNoFormsNoCredit() = assertEquals(
        listOf("almost completely empty", "virtually empty", "inadequately defended", "undefended", "unguarded", "unprotected"),
        lines("jitendex-garaaki"))

    @Test fun sankokuStartsWithTheMeaningNotTheHeadword() {
        assertEquals("Hacer que algo quede cerrado. 閉まるようにする。", lines("sankoku-es-shimeru").first())
        assertEquals("①〔enrollando o apretando〕 〔巻きつけたり、おさえつけたりして〕Apretar con fuerza desde alrededor, especialmente el cuello. 首などに、まわりから強く力を加える。",
            lines("sankoku-es-shimeru2").first())
    }

    @Test fun jitendexExampleSentencesAreNotMeanings() = assertEquals(listOf("psychologist"), lines("jitendex-shinrigakusha"))

    @Test fun furiganaIsHiddenInMeaningLines() {
        val raw = """[{"type":"structured-content","content":{"tag":"ruby","content":["食",{"tag":"rp","content":"("},{"tag":"rt","content":"た"},{"tag":"rp","content":")"},"べる"]}}]"""
        assertEquals(listOf("食べる"), GlossaryNodes.meaningLines(GlossaryNodes.build(raw)))
    }

    @Test fun oldJmdictHeadwordAndTagsLeaveTheMeaning() {
        assertEquals(listOf("psychologist"), GlossaryNodes.meaningLines(GlossaryNodes.build("しんりがくしゃ【心理学者】\n〔n〕\npsychologist")))
        assertEquals(listOf("with no regard to appearances; without caring about how one looks."),
            GlossaryNodes.meaningLines(GlossaryNodes.build("なりふりかまわず【なりふり構わず・形振り構わず】〔adv・exp〕\nwith no regard to appearances; without caring about how one looks.")))
    }

    @Test fun fanshiHeadwordWithMarksAndTagsLeavesTheMeaning() {
        assertEquals(listOf("I; me."), GlossaryNodes.meaningLines(GlossaryNodes.build("おれ・おらあ⛬・おり⛬・オレ【俺・己・🅁】\n〘pn〙\nI; me.")))
        assertEquals(listOf("I; me."), GlossaryNodes.meaningLines(GlossaryNodes.build("うら・おら【己・俺・俺ら】\n〘pn〙\n〘arch〙 I; me.")))
    }
}
