package kumahub.jiten

import org.json.JSONArray
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Paths

/**
 * JitenLexicon.write + map answer exactly as the parsed .tsv.gz. The small lexicon always runs; the real one when
 * KUMAPIE_JITEN_LEXICON is set (every key, every word), and Jiten's 1 434 cases parsed both ways when KUMAPIE_JITEN_CASES and
 * KUMAPIE_SUDACHI_DIC are set too (KUMAPIE_SUDACHI_USER: the user dictionary). Prints the load times.
 */
class JitenLexiconBinaryTest {
    @TempDir lateinit var dir: File

    private val tiny = """
        |#words 2 keys 3
        |W	100	n,uk	ichi1,nf02		50	K猫;Nねこ:::n	n@0
        |W	200	v1,exp,company		a	0	Nたべる	v1;exp@0
        |L	たべる	200
        |L	ねこ	100
        |L	猫	100 200
        |""".trimMargin()

    private fun word(lex: JitenLexicon, id: Int): String {
        val w = lex.getWord(id) ?: return "$id none"
        val m = lex.wordMeta(id)!!
        return "$id ${w.partsOfSpeech} ${w.priorities} ${w.origin} ${w.isFullyArchaic} " +
            w.forms.joinToString { "${it.readingIndex}/${it.text}/${it.formType}/${it.priorities}/${it.infoTags}/${it.isNoKanji}" } + " " +
            w.definitions.joinToString { "${it.partsOfSpeech}@${it.restrictedToReadingIndices}" } +
            " ${m.pos.toList()} ${m.priorityScoreKana} ${m.priorityScoreKanji} ${m.origin} ${m.isTrueName} ${lex.wordFrequencyRank(id)} " +
            "${lex.isNameOnly(id)} ${lex.isExpression(id)} ${lex.isKanjiBacked(id)} ${lex.isFullyArchaic(id)} ${lex.primaryPos(id)}"
    }

    private fun same(heap: JitenLexicon, mapped: JitenLexicon) {
        assertEquals("${heap.wordCount} ${heap.keyCount} ${heap.maxLookupKeyLength}", "${mapped.wordCount} ${mapped.keyCount} ${mapped.maxLookupKeyLength}")
        val words = java.util.BitSet()
        for (i in 0 until heap.keyCount) {
            assertEquals(heap.keyAt(i), mapped.keyAt(i))
            val ids = heap.idsAt(i)
            assert(ids.contentEquals(mapped.idsAt(i))) { heap.keyAt(i) }
            ids.forEach(words::set)
        }
        var id = words.nextSetBit(0)
        while (id >= 0) { assertEquals(word(heap, id), word(mapped, id)); id = words.nextSetBit(id + 1) }
        val a = heap.compoundHashSet(); val b = mapped.compoundHashSet()
        assertEquals(a.sorted, b.sorted); assertEquals(a.filter, b.filter)
        for (i in 0 until heap.keyCount) assertEquals(true, b.contains(hiraRollingHash(heap.keyAt(i))))
    }

    private fun roundTrip(heap: JitenLexicon): JitenLexicon = File(dir, "lex.bin").also { heap.write(it) }.let { JitenLexicon.map(it) }

    @Test fun theSmallLexiconMapsAsItParses() {
        val heap = JitenLexicon.load(tiny.byteInputStream())
        same(heap, roundTrip(heap))
    }

    @Test fun cachedWritesOnceThenMapsAndRebuildsAfterANewerTsv() {
        val tsv = File(dir, "lex.tsv").apply { writeText(tiny) }
        val bin = File(dir, "lex.bin")
        same(JitenLexicon.load(tiny.byteInputStream()), JitenLexicon.cached(tsv, bin))
        val made = bin.lastModified()
        JitenLexicon.cached(tsv, bin)
        assertEquals(made, bin.lastModified(), "a current file is mapped, not written again")
        // not a lexicon file (its own name: Windows can't overwrite a mapped file): rebuilt from the tsv
        val bad = File(dir, "bad.bin").apply { writeBytes(ByteArray(64)); setLastModified(tsv.lastModified() + 1000) }
        assertEquals(3, JitenLexicon.cached(tsv, bad).keyCount)
        assertEquals(3, JitenLexicon.map(bad).keyCount)
        // the tsv replaced by another one with an OLDER date: still rebuilt (the header keeps the tsv's length and date)
        val other = File(dir, "other.bin")
        JitenLexicon.cached(tsv, other)
        tsv.writeText(tiny.replace("L	たべる	200\n", "").replace("keys 3", "keys 2")); tsv.setLastModified(1_000_000_000L)
        assertEquals(2, JitenLexicon.cached(tsv, File(dir, "other2.bin").also { other.copyTo(it) }).keyCount)
    }

    @Test fun theRealLexiconMapsAsItParses() {
        val file = System.getenv("KUMAPIE_JITEN_LEXICON")?.let(::File)?.takeIf { it.exists() }
        assumeTrue(file != null)
        var t = System.nanoTime()
        val heap = file!!.inputStream().use { JitenLexicon.load(it) }
        val parsed = (System.nanoTime() - t) / 1_000_000
        val bin = File(dir, "lex.bin")
        t = System.nanoTime(); heap.write(bin); val wrote = (System.nanoTime() - t) / 1_000_000
        t = System.nanoTime(); val mapped = JitenLexicon.map(bin); val mapMs = (System.nanoTime() - t) / 1_000_000
        println("JITEN BINARY: parsed $parsed ms, wrote $wrote ms (${bin.length() / 1_000_000} MB), mapped $mapMs ms")
        same(heap, mapped)

        val cases = System.getenv("KUMAPIE_JITEN_CASES")?.let(::File)?.takeIf { it.exists() }
        val dic = System.getenv("KUMAPIE_SUDACHI_DIC")
        if (cases == null || dic == null) return
        val user = System.getenv("KUMAPIE_SUDACHI_USER")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
        fun parser(lex: JitenLexicon) = JitenParser(lex, MorphologicalAnalyser(lex, Paths.get(dic), user))
        val a = parser(heap)
        t = System.nanoTime(); val b = parser(mapped); val init = (System.nanoTime() - t) / 1_000_000
        val all = JSONArray(cases.readText())
        fun ms(block: () -> Unit): Long { val s = System.nanoTime(); block(); return (System.nanoTime() - s) / 1_000_000 }
        val deconj = ms { Deconjugator.instance }
        val first = ms { b.parseText("猫") }
        val second = ms { b.parseText(all.getJSONObject(0).getString("text")) }
        println("JITEN BINARY: parser on the mapped file $init ms, deconjugator $deconj ms, first parse $first ms, next $second ms")
        var ta = 0L; var tb = 0L
        for (i in 0 until all.length()) {
            val text = all.getJSONObject(i).getString("text")
            fun words(p: JitenParser) = p.parseText(text).map { "${it.originalText}/${it.wordId}/${it.readingIndex}/${it.conjugations}" }
            var x: List<String> = emptyList(); var y: List<String> = emptyList()
            ta += ms { x = words(a) }; tb += ms { y = words(b) }
            assertEquals(x, y, text)
        }
        println("JITEN BINARY: ${all.length()} cases, heap $ta ms, mapped $tb ms")
    }
}
