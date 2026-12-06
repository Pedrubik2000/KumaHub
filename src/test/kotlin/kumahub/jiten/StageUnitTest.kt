package kumahub.jiten

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class StageUnitTest {
    private val analyser = MorphologicalAnalyser(null)

    private fun tok(
        text: String, pos: PartOfSpeech, dict: String = text, reading: String = text, norm: String = dict,
        start: Int = -1, end: Int = -1,
    ) = WordInfo().apply {
        this.text = text
        partOfSpeech = pos
        dictionaryForm = dict
        normalizedForm = norm
        this.reading = reading
        startOffset = start
        endOffset = end
    }

    private fun run(stage: String, vararg input: WordInfo) = analyser.applyStageForTesting(stage, input.toMutableList())

    private fun texts(l: List<WordInfo>) = l.map { it.text }

    @Test fun stageNamesFollowPipelineOrder() {
        val names = analyser.getPipelineStageNamesForTesting()
        assertTrue(names.isNotEmpty())
        assertEquals(names.size, names.toSet().size)
        assertEquals("splitOovGarbageTokens", names.first())
        assertEquals("fixReadingAmbiguity", names.last())
        assertTrue(names.indexOf("splitTatteParticle") < names.indexOf("repairQuotativeTte"))
        assertTrue(names.indexOf("repairQuotativeTte") < names.indexOf("combineTte"))
        assertTrue(names.indexOf("combineTte") < names.indexOf("combineFinal"))
    }

    @Test fun combineTteJoinsGeminateAndTe() {
        val out = run("combineTte",
            tok("行っ", PartOfSpeech.Verb, start = 0, end = 2, reading = "イッ"),
            tok("て", PartOfSpeech.Particle, start = 2, end = 3, reading = "テ"))
        assertEquals(listOf("行って"), texts(out))
        assertEquals("イッテ", out[0].reading)
        assertEquals(0, out[0].startOffset)
        assertEquals(3, out[0].endOffset)
    }

    @Test fun combineTteLeavesNonGeminateAlone() {
        val input = mutableListOf(tok("行き", PartOfSpeech.Verb), tok("て", PartOfSpeech.Particle))
        assertSame(input, analyser.applyStageForTesting("combineTte", input))
    }

    @Test fun combineToNaruMergesAfterNoun() {
        val out = run("combineToNaru",
            tok("元", PartOfSpeech.Noun, start = 0, end = 1),
            tok("と", PartOfSpeech.Particle, start = 1, end = 2),
            tok("なり", PartOfSpeech.Verb, dict = "なる", start = 2, end = 4))
        assertEquals(listOf("元", "となり"), texts(out))
        assertEquals("となり", out[1].reading)
        assertEquals(PartOfSpeech.Verb, out[1].partOfSpeech)
        assertEquals("となる", out[1].dictionaryForm)
        assertEquals("なる", out[1].normalizedForm)
        assertEquals(1, out[1].startOffset)
        assertEquals(4, out[1].endOffset)
    }

    @Test fun combineToNaruLeavesAfterVerbAlone() {
        val input = mutableListOf(
            tok("行く", PartOfSpeech.Verb), tok("と", PartOfSpeech.Particle), tok("なり", PartOfSpeech.Verb, dict = "なる"))
        assertSame(input, analyser.applyStageForTesting("combineToNaru", input))
    }

    @Test fun combineQuotativeToIuMakesConjunction() {
        val out = run("combineQuotativeToIu",
            tok("って", PartOfSpeech.Particle, start = 0, end = 2),
            tok("いう", PartOfSpeech.Verb, start = 2, end = 4))
        assertEquals(1, out.size)
        assertEquals("っていう", out[0].text)
        assertEquals(PartOfSpeech.Conjunction, out[0].partOfSpeech)
        assertEquals("ッテイウ", out[0].reading)
        assertEquals(4, out[0].endOffset)
    }

    @Test fun combineQuotativeToIuLeavesOtherVerbAlone() {
        val input = mutableListOf(tok("って", PartOfSpeech.Particle), tok("言う", PartOfSpeech.Verb))
        assertSame(input, analyser.applyStageForTesting("combineQuotativeToIu", input))
    }

    @Test fun repairTteNaniSplitsTteNaNi() {
        val out = run("repairTteNani",
            tok("ってな", PartOfSpeech.Particle, start = 0, end = 3),
            tok("に", PartOfSpeech.Particle, start = 3, end = 4))
        assertEquals(listOf("って", "なに"), texts(out))
        assertEquals(PartOfSpeech.Particle, out[0].partOfSpeech)
        assertEquals("ッテ", out[0].reading)
        assertEquals("って", out[0].dictionaryForm)
        assertEquals(2, out[0].endOffset)
        assertEquals(PartOfSpeech.Noun, out[1].partOfSpeech)
        assertEquals(1577100, out[1].preMatchedWordId)
        assertEquals(2, out[1].startOffset)
        assertEquals(4, out[1].endOffset)
    }

    @Test fun repairTteNaniMergesThreeTokenForm() {
        val out = run("repairTteNani",
            tok("って", PartOfSpeech.Particle, start = 0, end = 2),
            tok("な", PartOfSpeech.Particle, start = 2, end = 3),
            tok("に", PartOfSpeech.Particle, start = 3, end = 4))
        assertEquals(listOf("って", "なに"), texts(out))
        assertEquals(PartOfSpeech.Noun, out[1].partOfSpeech)
        assertEquals(1577100, out[1].preMatchedWordId)
        assertEquals(2, out[1].startOffset)
        assertEquals(4, out[1].endOffset)
    }

    @Test fun repairTteNaniLeavesTteNiAlone() {
        val input = mutableListOf(tok("って", PartOfSpeech.Particle), tok("に", PartOfSpeech.Particle))
        assertSame(input, analyser.applyStageForTesting("repairTteNani", input))
    }

    @Test fun splitTawakeNounAfterVerb() {
        val out = run("splitTawakeNoun",
            tok("言っ", PartOfSpeech.Verb, start = 0, end = 2),
            tok("たわけ", PartOfSpeech.Noun, start = 2, end = 5))
        assertEquals(listOf("言っ", "た", "わけ"), texts(out))
        assertEquals(PartOfSpeech.Auxiliary, out[1].partOfSpeech)
        assertEquals(PartOfSpeech.Noun, out[2].partOfSpeech)
        assertEquals(3, out[1].endOffset)
        assertEquals(3, out[2].startOffset)
    }

    @Test fun splitTawakeNounKeepsSentenceInitial() {
        assertEquals(listOf("たわけ"), texts(run("splitTawakeNoun", tok("たわけ", PartOfSpeech.Noun))))
    }

    @Test fun splitDoushiteContractionSplitsThree() {
        val out = run("splitDoushiteContraction",
            tok("どうして", PartOfSpeech.Adverb, start = 0, end = 4),
            tok("た", PartOfSpeech.Auxiliary, start = 4, end = 5))
        assertEquals(listOf("どう", "し", "て", "た"), texts(out))
        assertEquals("する", out[1].dictionaryForm)
        assertEquals(4, out[2].endOffset)
        assertEquals("てる", out[2].dictionaryForm)
        assertEquals(PartOfSpeech.Auxiliary, out[2].partOfSpeech)
        assertEquals(2, out[0].endOffset)
    }

    @Test fun splitDoushiteContractionNeedsOffsets() {
        val input = mutableListOf(tok("どうして", PartOfSpeech.Adverb), tok("た", PartOfSpeech.Auxiliary))
        assertSame(input, analyser.applyStageForTesting("splitDoushiteContraction", input))
    }

    @Test fun splitEmphaticMoSuruSplitsMoshi() {
        val out = run("splitEmphaticMoSuru",
            tok("食べ", PartOfSpeech.Verb, dict = "食べる", start = 0, end = 2),
            tok("もし", PartOfSpeech.Adverb, start = 2, end = 4),
            tok("ない", PartOfSpeech.Auxiliary, start = 4, end = 6))
        assertEquals(listOf("食べ", "も", "し", "ない"), texts(out))
        assertEquals(PartOfSpeech.Particle, out[1].partOfSpeech)
        assertEquals(2, out[1].startOffset)
        assertEquals(3, out[1].endOffset)
        assertEquals(3, out[2].startOffset)
        assertEquals(4, out[2].endOffset)
        assertEquals("する", out[2].dictionaryForm)
        assertEquals(1157170, out[2].preMatchedWordId)
    }

    @Test fun splitEmphaticMoSuruLeavesDictionaryFormPrev() {
        val input = mutableListOf(
            tok("食べる", PartOfSpeech.Verb, start = 0, end = 3),
            tok("もし", PartOfSpeech.Adverb, start = 3, end = 5),
            tok("ない", PartOfSpeech.Auxiliary, start = 5, end = 7))
        assertSame(input, analyser.applyStageForTesting("splitEmphaticMoSuru", input))
    }

    @Test fun splitTanSuffixMovesTaToPrevious() {
        val out = run("splitTanSuffix",
            tok("来て", PartOfSpeech.Verb, start = 0, end = 2),
            tok("たん", PartOfSpeech.Suffix, start = 2, end = 4),
            tok("だ", PartOfSpeech.Auxiliary, start = 4, end = 5))
        assertEquals(listOf("来てた", "ん", "だ"), texts(out))
        assertEquals(3, out[0].endOffset)
        assertEquals(PartOfSpeech.Particle, out[1].partOfSpeech)
        assertEquals("の", out[1].dictionaryForm)
        assertEquals(3, out[1].startOffset)
        assertEquals(4, out[1].endOffset)
    }

    @Test fun splitTanSuffixUsesDeconjugatorForPastStem() {
        val out = run("splitTanSuffix",
            tok("来", PartOfSpeech.Verb, start = 0, end = 1),
            tok("たん", PartOfSpeech.Suffix, start = 1, end = 3),
            tok("だ", PartOfSpeech.Auxiliary, start = 3, end = 4))
        assertEquals(listOf("来た", "ん", "だ"), texts(out))
        assertEquals(2, out[0].endOffset)
        assertEquals(2, out[1].startOffset)
    }

    @Test fun splitTanSuffixNeedsFollowingCopula() {
        val input = mutableListOf(tok("来て", PartOfSpeech.Verb), tok("たん", PartOfSpeech.Suffix), tok("が", PartOfSpeech.Particle))
        assertEquals(listOf("来て", "たん", "が"), texts(analyser.applyStageForTesting("splitTanSuffix", input)))
    }

    @Test fun splitTatteParticleSplitsDanaShelf() {
        val out = run("splitTatteParticle",
            tok("だな", PartOfSpeech.Noun, norm = "棚", start = 0, end = 2),
            tok("。", PartOfSpeech.SupplementarySymbol, start = 2, end = 3))
        assertEquals(listOf("だ", "な", "。"), texts(out))
        assertEquals(PartOfSpeech.Auxiliary, out[0].partOfSpeech)
        assertEquals(PartOfSpeechSection.SentenceEndingParticle, out[1].partOfSpeechSection1)
        assertEquals(1, out[1].startOffset)
    }

    @Test fun splitTatteParticleLeavesPlainNounAlone() {
        val input = mutableListOf(tok("だな", PartOfSpeech.Noun, norm = "だな"), tok("。", PartOfSpeech.SupplementarySymbol))
        assertSame(input, analyser.applyStageForTesting("splitTatteParticle", input))
    }

    @Test fun splitTatteParticleSplitsKatteAfterVerb() {
        val out = run("splitTatteParticle",
            tok("行く", PartOfSpeech.Verb, start = 0, end = 2),
            tok("かって", PartOfSpeech.Adverb, reading = "カツテ", start = 2, end = 5))
        assertEquals(listOf("行く", "か", "って"), texts(out))
        assertEquals(PartOfSpeechSection.SentenceEndingParticle, out[1].partOfSpeechSection1)
        assertEquals(3, out[1].endOffset)
        assertEquals(PartOfSpeechSection.ConjunctionParticle, out[2].partOfSpeechSection1)
        assertEquals(3, out[2].startOffset)
        assertEquals(5, out[2].endOffset)
    }

    @Test fun splitTatteParticleSplitsItatteAfterConjunctiveTe() {
        val te = tok("て", PartOfSpeech.Particle, start = 0, end = 1).apply { partOfSpeechSection1 = PartOfSpeechSection.ConjunctionParticle }
        val out = run("splitTatteParticle", te, tok("いたって", PartOfSpeech.Adverb, reading = "イタッテ", start = 1, end = 5))
        assertEquals(listOf("て", "い", "た", "って"), texts(out))
        assertEquals(PartOfSpeech.Verb, out[1].partOfSpeech)
        assertEquals("いる", out[1].dictionaryForm)
        assertEquals(PartOfSpeech.Auxiliary, out[2].partOfSpeech)
        assertEquals(3, out[3].startOffset)
        assertEquals(5, out[3].endOffset)
    }

    @Test fun splitTatteParticleKeepsKatteWithoutVerbBefore() {
        val input = mutableListOf(
            tok("私", PartOfSpeech.Pronoun), tok("かって", PartOfSpeech.Adverb, reading = "カツテ"))
        assertSame(input, analyser.applyStageForTesting("splitTatteParticle", input))
    }
}
