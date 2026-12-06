package kumahub.jiten

data class ParsedOccurrence(val wordId: Int, val readingIndex: Int, val surface: String)

internal data class ProcessedWord(val word: DeckWord?, val margin: Int?, val candidates: MutableList<FormCandidate>?)

internal data class SentencePair(val word: WordInfo, val result: DeckWord?, val margin: Int?)

internal data class DedupKey(
    val text: String,
    val pos: PartOfSpeech,
    val dictionaryForm: String,
    val reading: String,
    val isPersonNameContext: Boolean,
    val isNameLike: Boolean,
    val preMatchedWordId: Int?,
)

internal enum class ProcessWordStatus { Resolved, FilteredOut, Unresolved }

internal class ProcessWordResult private constructor(
    val status: ProcessWordStatus,
    val word: DeckWord? = null,
    val margin: Int? = null,
    val firstPassCandidates: MutableList<FormCandidate>? = null,
) {
    companion object {
        fun fromResolved(word: DeckWord, margin: Int? = null, firstPassCandidates: MutableList<FormCandidate>? = null) =
            ProcessWordResult(ProcessWordStatus.Resolved, word, margin, firstPassCandidates)

        val FilteredOut = ProcessWordResult(ProcessWordStatus.FilteredOut)
        val Unresolved = ProcessWordResult(ProcessWordStatus.Unresolved)
    }
}

internal const val HASH_BASE = 131L

internal fun hiraRollingHash(s: String): Long {
    var h = 0L
    for (ch in s) {
        val c = if (ch in 'ァ'..'ヶ') ch - 0x60 else ch
        h = h * HASH_BASE + c.code
    }
    return h
}

internal class FilteredHashSet(val sorted: java.nio.LongBuffer, val filter: java.nio.LongBuffer) {
    constructor(hashes: LongArray) : this(java.nio.LongBuffer.wrap(hashes.copyOf().also { it.sort() }), java.nio.LongBuffer.wrap(LongArray((1 shl FilterBits) / 64))) {
        for (k in 0 until sorted.limit()) {
            val slot = slot(sorted[k])
            filter.put((slot ushr 6).toInt(), filter[(slot ushr 6).toInt()] or (1L shl (slot and 63).toInt()))
        }
    }

    fun contains(hash: Long): Boolean {
        val slot = slot(hash)
        if ((filter[(slot ushr 6).toInt()] and (1L shl (slot and 63).toInt())) == 0L) return false
        var lo = 0; var hi = sorted.limit() - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val x = sorted[mid]
            if (x < hash) lo = mid + 1 else if (x > hash) hi = mid - 1 else return true
        }
        return false
    }

    private companion object {
        const val FilterBits = 25
        fun slot(hash: Long): Long = (hash * -0x61c8864680b583ebL) ushr (64 - FilterBits)
    }
}

class JitenParser(val lexicon: JitenLexicon, val analyser: MorphologicalAnalyser) {
    internal val deconjugator: Deconjugator get() = Deconjugator.instance

    internal val compoundHashSet: FilteredHashSet
    internal val maxLookupKeyLength: Int
    internal val hashBasePowers: LongArray

    internal val compoundScratchSet = LinkedHashSet<String>()

    private val jmDictCache = HashMap<Int, JmDictWord>()

    init {
        analyser.hasCompoundLookup = lexicon::hasLookupForCompound
        analyser.hasNonNameCompoundLookup = lexicon::hasNonNameLookup
        analyser.hasPrioritizedNonNameCompoundLookup = lexicon::hasPrioritizedNonNameLookup
        analyser.hasKanaAppropriateCompoundLookup = lexicon::hasKanaAppropriateLookup
        analyser.hasSuruVerbCompoundLookup = lexicon::hasSuruVerbLookup
        analyser.getNonNameCompoundWordId = lexicon::getNonNameCompoundId
        analyser.getNonNameCompoundFrequencyRank = lexicon::getBestNonNameFrequencyRank
        analyser.hasVerbOrAdjectiveLookup = lexicon::hasVerbOrAdjectiveLookup
        analyser.hasExpressionLookup = lexicon::hasExpressionLookup
        analyser.hasCounterSenseLookup = lexicon::hasCounterSenseAvailable

        compoundHashSet = lexicon.compoundHashSet()
        val maxLen = lexicon.maxLookupKeyLength
        maxLookupKeyLength = maxLen
        hashBasePowers = LongArray(maxLen + 1)
        hashBasePowers[0] = 1
        for (i in 1..maxLen) hashBasePowers[i] = hashBasePowers[i - 1] * HASH_BASE
    }


    internal fun preprocessSentences(sentences: List<SentenceInfo>, protectedSurfaces: Set<String>? = null) {
        fun dbgDump(label: String) {
            if (StageDebug) println("[prep] $label: " + sentences.flatMap { it.words }.joinToString("|") { it.word.text })
        }

        cleanSentenceTokens(sentences)
        dbgDump("CleanSentenceTokens")
        splitSuruInflectionsForNounCompounding(sentences)
        splitUnknownNounTokens(sentences, protectedSurfaces)
        dbgDump("SplitUnknownNounTokens")

        combineNounCompounds(sentences)
        dbgDump("CombineNounCompounds")

        reclassifyLeftoverPrefixChars(sentences)
        dbgDump("ReclassifyLeftoverPrefixChars")

        combineCompounds(sentences)
        dbgDump("CombineCompounds")

        combineExpressions(sentences)
        dbgDump("CombineExpressions")

        combineLexicalAdverbs(sentences)
        dbgDump("CombineLexicalAdverbs")

        repairLongVowels(sentences)
        dbgDump("RepairLongVowels")

        filterOrphanedMisparses(sentences)
        validateGrammaticalSequences(sentences)
        stripTrailingParticles(sentences)

        pinCompoundVerbTails(sentences)

        ResegmentationEngine.tryImproveUncertainSpans(sentences, lexicon, protectedSurfaces)

        markPersonNameHonorificContexts(sentences)
    }

    internal fun isClassicalSentence(sentenceWords: List<SentencePair>): Boolean =
        sentenceWords.any { it.word.text in ClassicalMarkerSurfaces }

    private fun isPersonNameNoun(w: WordInfo): Boolean =
        PosMapper.isNameLikeSudachiNoun(w.partOfSpeech, w.partOfSpeechSection1, w.partOfSpeechSection2, w.partOfSpeechSection3) &&
            (w.hasPartOfSpeechSection(PartOfSpeechSection.PersonName) ||
                w.hasPartOfSpeechSection(PartOfSpeechSection.FamilyName) ||
                w.hasPartOfSpeechSection(PartOfSpeechSection.Name))

    internal fun markPersonNameHonorificContexts(sentences: List<SentenceInfo>) {
        for (sentence in sentences) {
            if (sentence.words.size < 2) continue
            for (i in 0 until sentence.words.size - 1) {
                val current = sentence.words[i].word
                val next = sentence.words[i + 1].word

                if (next.text !in PersonHonorifics) continue
                if (current.text in HonorificExclusions) continue

                if (current.partOfSpeech == PartOfSpeech.Noun && WanaKana.isKatakana(current.text)) {
                    current.isPersonNameContext = true
                    continue
                }

                if (!isPersonNameNoun(current)) continue
                current.isPersonNameContext = true
            }
        }
    }

    internal fun propagatePersonNameContextsAll(allTexts: List<List<SentenceInfo>>) {
        val confirmedNames = HashSet<String>()
        for (sentences in allTexts) for (sentence in sentences) for (sw in sentence.words)
            if (sw.word.isPersonNameContext) confirmedNames.add(sw.word.text)

        if (confirmedNames.isEmpty()) return

        for (sentences in allTexts) for (sentence in sentences) for (sw in sentence.words) {
            val word = sw.word
            if (word.isPersonNameContext) continue
            if (word.text !in confirmedNames) continue
            if (!isPersonNameNoun(word)) continue
            word.isPersonNameContext = true
        }
    }

    internal fun propagatePersonNameContexts(sentences: List<SentenceInfo>) = propagatePersonNameContextsAll(listOf(sentences))

    internal fun isNameSplitCandidate(w: WordInfo): Boolean =
        (PosMapper.isNounForCompounding(w.partOfSpeech) || w.partOfSpeech == PartOfSpeech.Counter ||
            (w.partOfSpeech == PartOfSpeech.Particle && (w.text == "乃" || w.text == "之"))) &&
            w.text.isNotEmpty() &&
            (w.text.all(JapaneseTextHelper::isKanji) || WanaKana.isKatakana(w.text))

    internal fun mergeConfirmedNameSplits(allTexts: List<List<SentenceInfo>>) {
        val confirmed = HashSet<String>()

        for (sentences in allTexts) for (sentence in sentences) {
            val words = sentence.words
            for (i in words.indices) {
                if (words[i].word.isPersonNameContext && words[i].word.text.length >= 2) confirmed.add(words[i].word.text)

                if (i + 2 >= words.size || words[i + 2].word.text !in PersonHonorifics) continue

                val a = words[i].word
                val b = words[i + 1].word
                if (!isNameSplitCandidate(a) || !isNameSplitCandidate(b)) continue

                val joined = a.text + b.text
                if (joined.length > 6) continue

                if (lexicon.lookup(joined)?.any(lexicon::isNameOnly) == true) confirmed.add(joined)
            }
        }

        if (confirmed.isEmpty()) return

        for (sentences in allTexts) for (sentence in sentences) {
            val words = sentence.words
            var i = 0
            while (i < words.size - 1) {
                val (a, posA, lenA) = words[i]
                val (b, _, lenB) = words[i + 1]
                if (isNameSplitCandidate(a) && isNameSplitCandidate(b)) {
                    val joined = a.text + b.text
                    if (joined in confirmed) {
                        val mergedWord = a.copy().apply {
                            text = joined
                            dictionaryForm = joined
                            normalizedForm = joined
                            partOfSpeech = PartOfSpeech.Noun
                            reading = a.reading + b.reading
                            endOffset = b.endOffset
                            isPersonNameContext = true
                        }
                        words[i] = SentenceWord(mergedWord, posA, lenA + lenB)
                        words.removeAt(i + 1)
                    }
                }
                i++
            }
        }
    }

    internal fun splitSuruInflectionsForNounCompounding(sentences: List<SentenceInfo>) {
        fun getSuruSplitSuffixPrefix(surface: String): String? = when {
            surface.startsWith("して") -> "して"
            surface.startsWith("した") -> "した"
            surface.startsWith("し") -> "し"
            surface.startsWith("され") -> "され"
            surface.startsWith("させ") -> "させ"
            else -> null
        }

        fun hasLookup(key: String): Boolean {
            if (lexicon.lookup(key)?.isNotEmpty() == true) return true
            val hiraganaKey = KanaConverter.toHiragana(key, convertLongVowelMark = false)
            return hiraganaKey != key && lexicon.lookup(hiraganaKey)?.isNotEmpty() == true
        }

        for (sentence in sentences) {
            if (sentence.words.size < 2) continue

            var i = 1
            while (i < sentence.words.size) {
                val (word, position, _) = sentence.words[i]
                val dict = word.dictionaryForm
                val baseNoun = when {
                    dict.isEmpty() -> null
                    dict.endsWith("する") && dict.length > 2 -> dict.dropLast(2)
                    word.hasPartOfSpeechSection(PartOfSpeechSection.PossibleSuru) -> dict
                    else -> null
                }
                if (baseNoun.isNullOrEmpty() || !word.text.startsWith(baseNoun)) { i++; continue }

                val suffixSurface = word.text.substring(baseNoun.length)
                if (getSuruSplitSuffixPrefix(suffixSurface) == null) { i++; continue }

                var bestStart = -1
                for (windowSize in minOf(5, i + 1) downTo 2) {
                    val nounCount = windowSize - 1
                    val start = i - nounCount
                    if (start < 0) continue
                    if ((start until i).any { !PosMapper.isNounForCompounding(sentence.words[it].word.partOfSpeech) }) continue
                    val combined = concatTokenTexts(sentence.words, start, nounCount) + baseNoun
                    if (hasLookup(combined)) {
                        bestStart = start
                        break
                    }
                }
                if (bestStart == -1) { i++; continue }

                val nounWord = word.copy().apply {
                    text = baseNoun
                    partOfSpeech = PartOfSpeech.Noun
                    dictionaryForm = baseNoun
                    normalizedForm = if (word.normalizedForm.isEmpty()) baseNoun else word.normalizedForm
                    reading = KanaConverter.toHiragana(baseNoun, convertLongVowelMark = false)
                }
                val suruWord = WordInfo().apply {
                    text = suffixSurface
                    partOfSpeech = PartOfSpeech.Verb
                    dictionaryForm = "する"
                    normalizedForm = "する"
                    reading = KanaConverter.toHiragana(suffixSurface, convertLongVowelMark = false)
                }

                val baseLen = nounWord.text.length
                sentence.words[i] = SentenceWord(nounWord, position, baseLen)
                sentence.words.add(i + 1, SentenceWord(suruWord, position + baseLen, suruWord.text.length))
                i += 2
            }
        }
    }

    internal fun extractWordInfos(sentences: List<SentenceInfo>): MutableList<WordInfo> =
        sentences.flatMap { it.words }.filter { it.word.partOfSpeech != PartOfSpeech.SupplementarySymbol }
            .mapTo(ArrayList()) { it.word }

    internal fun collectUniqueWordInfos(wordInfos: List<WordInfo>): MutableList<WordInfo> {
        val seen = HashSet<DedupKey>()
        return wordInfos.filterTo(ArrayList()) { seen.add(getDedupKey(it)) }
    }


    internal fun processWordsInBatches(
        words: List<WordInfo>,
        deconjugator: Deconjugator = this.deconjugator,
        batchSize: Int = 1000,
        nameEntrySurfaces: Set<String>? = null,
    ): MutableList<ProcessedWord> {
        val allProcessedWords = ArrayList<ProcessedWord>(words.size)

        var i = 0
        while (i < words.size) {
            val batch = words.subList(i, minOf(i + batchSize, words.size))
            val batchWordCache = HashMap<Int, JmDictWord>()

            val batchResults = batch.map { processWord(it, deconjugator, batchWordCache) }

            for (j in batch.indices) {
                val result = batchResults[j]
                val surface = batch[j].text

                if (nameEntrySurfaces != null && surface in nameEntrySurfaces) {
                    val shouldOverride = !isRiskyNameEntry(surface) || batch[j].isPersonNameContext
                    val overrideWord = if (shouldOverride) resolveAsNameEntry(surface, batchWordCache) else null
                    if (overrideWord != null) {
                        allProcessedWords.add(ProcessedWord(overrideWord, Int.MAX_VALUE, null))
                        continue
                    }
                }

                val w = result.word
                if (w != null && surface.length >= 2 && surface.all { it in NumeralKanji || it == '万' || it == '億' || it == '兆' }) {
                    val meta = lexicon.wordMeta(w.wordId)
                    if (meta != null && meta.pos.isNotEmpty() &&
                        meta.pos.all { it == PartOfSpeech.Name || it == PartOfSpeech.Unknown }) {
                        allProcessedWords.add(ProcessedWord(null, null, null))
                        continue
                    }
                }

                allProcessedWords.add(ProcessedWord(result.word, result.margin, result.firstPassCandidates))
            }
            i += batchSize
        }
        return allProcessedWords
    }

    internal fun resolveAsNameEntry(surface: String, batchWordCache: MutableMap<Int, JmDictWord>?): DeckWord? {
        val candidates = lexicon.lookup(surface)
        if (candidates == null || candidates.isEmpty()) return null

        val wordCache = getWordsWithCache(candidates.asList(), batchWordCache)

        var fallback: DeckWord? = null
        for (id in candidates) {
            val word = wordCache[id] ?: continue
            if (!word.cachedPOS.all { it == PartOfSpeech.Name || it == PartOfSpeech.Unknown }) continue

            var readingIndex = getBestReadingIndex(word, surface)
            if (readingIndex == 255) readingIndex = 0

            val deckWord = DeckWord(wordId = word.wordId, originalText = surface, readingIndex = readingIndex,
                partsOfSpeech = word.cachedPOS.toMutableList(), origin = word.origin)
            if (word.forms.any { it.readingIndex == readingIndex && it.text == surface }) return deckWord

            if (fallback == null) fallback = deckWord
        }
        return fallback
    }

    fun getWords(wordIds: Iterable<Int>): Map<Int, JmDictWord> = getWordsWithCache(wordIds, null)

    fun parseText(text: String, preserveStopToken: Boolean = false): List<DeckWord> {
        val (cleanText, furiganaHints) = FuriganaHintExtractor.extract(text)

        analyser.interactive = true
        val (sentences, cleanedOriginal) = analyser.parseWithCleanedOriginal(cleanText, preserveStopToken = preserveStopToken)

        val cleanedOriginalFlat = cleanedOriginal.replace("\r", "").replace("\n", "")
        val relocatedHints = if (furiganaHints.isNotEmpty() && cleanedOriginalFlat.isNotEmpty())
            FuriganaHintExtractor.relocateToCleanedOriginal(cleanedOriginalFlat, furiganaHints, cleanText) else null

        preprocessSentences(sentences)
        mergeConfirmedNameSplits(listOf(sentences))
        propagatePersonNameContexts(sentences)
        var wordInfos = extractWordInfos(sentences)
        var processedWithMargins: List<ProcessedWord> = processWordsInBatches(wordInfos, deconjugator)

        val marginMap = buildMarginMap(sentences, processedWithMargins)
        val candidateLookup = HashMap<DedupKey, MutableList<FormCandidate>>()

        if (ResegmentationEngine.tryResegmentLowConfidenceTokens(sentences, lexicon, marginMap)) {
            val oldResultLookup = HashMap<DedupKey, Pair<DeckWord?, Int?>>()
            for (i in wordInfos.indices) {
                val key = getDedupKey(wordInfos[i])
                oldResultLookup.putIfAbsent(key, processedWithMargins[i].word to processedWithMargins[i].margin)
                processedWithMargins[i].candidates?.let { candidateLookup.putIfAbsent(key, it) }
            }

            wordInfos = extractWordInfos(sentences)

            val newTokens = wordInfos.filter { getDedupKey(it) !in oldResultLookup }
            if (newTokens.isNotEmpty()) {
                val newResults = processWordsInBatches(newTokens, deconjugator)
                for (i in newTokens.indices) {
                    val key = getDedupKey(newTokens[i])
                    oldResultLookup.putIfAbsent(key, newResults[i].word to newResults[i].margin)
                    newResults[i].candidates?.let { candidateLookup.putIfAbsent(key, it) }
                }
            }

            processedWithMargins = wordInfos.map { wi ->
                val key = getDedupKey(wi)
                val r = oldResultLookup[key]
                if (r != null) ProcessedWord(r.first, r.second, candidateLookup[key]) else ProcessedWord(null, null, null)
            }
        } else {
            for (i in wordInfos.indices)
                processedWithMargins[i].candidates?.let { candidateLookup.putIfAbsent(getDedupKey(wordInfos[i]), it) }
        }

        var corrected = applyAdjacentScoring(sentences, processedWithMargins, candidateLookup, relocatedHints)
        corrected = applyMisparseGates(sentences, corrected)
        return excludeFinalMisparses(corrected)
    }

    internal fun flatLineBreakOffsets(text: String): List<Int> {
        val offsets = ArrayList<Int>()
        var flatPos = 0
        for (c in text) {
            if (c == '\n') {
                if (flatPos > 0 && (offsets.isEmpty() || offsets.last() != flatPos)) offsets.add(flatPos)
            } else if (c != '\r') {
                flatPos++
            }
        }
        return offsets
    }

    internal fun getWordsWithCache(wordIds: Iterable<Int>, batchCache: MutableMap<Int, JmDictWord>?): Map<Int, JmDictWord> {
        if (batchCache == null) return jmDictCacheGetWords(wordIds)

        val distinct = wordIds.distinct()
        val result = HashMap<Int, JmDictWord>(distinct.size)
        val needed = ArrayList<Int>()
        for (id in distinct) {
            val cached = batchCache[id]
            if (cached != null) result[id] = cached else needed.add(id)
        }
        if (needed.isNotEmpty()) {
            for ((id, word) in jmDictCacheGetWords(needed)) {
                result[id] = word
                batchCache.putIfAbsent(id, word)
            }
        }
        return result
    }

    private fun jmDictCacheGetWords(wordIds: Iterable<Int>): Map<Int, JmDictWord> {
        val result = HashMap<Int, JmDictWord>()
        for (id in wordIds) {
            val word = jmDictCache[id] ?: lexicon.getWord(id)?.also {
                PriorityOverrides.apply(it)
                jmDictCache[id] = it
            } ?: continue
            result[id] = word
        }
        return result
    }

    internal fun appendDistinct(first: List<Int>, second: List<Int>): MutableList<Int> {
        val seen = HashSet(first)
        val merged = ArrayList<Int>(first.size + second.size)
        merged.addAll(first)
        for (id in second) if (seen.add(id)) merged.add(id)
        return merged
    }


    internal fun isHashFoldSafeChar(c: Char): Boolean =
        (c in 'ぁ'..'ゔ' && c != 'ゎ') || (c in 'ァ'..'ヴ' && c != 'ヮ') || c == 'ー' || c == '々' ||
            c in '一'..'鿿'

    internal fun isHashFoldSafe(s: String): Boolean = s.all(::isHashFoldSafeChar)

    internal fun prefixTailMayMatch(prefixSafe: Boolean, prefixLenOk: Boolean, prefixHash: Long, prefixLen: Int, tail: String): Boolean {
        if (!prefixSafe || !isHashFoldSafe(tail)) return true
        return prefixLenOk && tail.length <= maxLookupKeyLength && prefixLen + tail.length <= maxLookupKeyLength &&
            compoundHashSet.contains(prefixHash * hashBasePowers[tail.length] + hiraRollingHash(tail))
    }

    internal companion object {
        private val StageDebug: Boolean = !System.getenv("JITEN_STAGE_DEBUG").isNullOrEmpty()

        val TokenCleanRegex = Regex("[^a-zA-Z0-9\\u3040-\\u309F\\u30A0-\\u30FF\\u4E00-\\u9FAF\\uFF21-\\uFF3A\\uFF41-\\uFF5A\\uFF10-\\uFF19\\u3005．]")
        val SmallTsuLongVowelRegex = Regex("ッー")
        val MultiLongVowelRegex = Regex("ー{2,}")
        val DialogueRegex = Regex("[「『].{0,200}?[」』]", RegexOption.DOT_MATCHES_ALL)

        val OpeningQuoteChars: Set<Char> = hashSetOf('「', '『', '（', '〈', '《', '【', '〔', '｢', '(', '“', '‘', '"', '\'')

        val MisparsesRemove: Set<String> = hashSetOf(
            "そ", "る", "ま", "ふ", "ち", "ほ", "す", "じ", "なさ", "い", "ぴ", "ふあ", "ぷ", "ちゅ", "にっ", "じら", "タ", "け", "イ", "イッ", "ほっ", "そっ",
            "ウー", "うー", "ううう", "うう", "ウウウウ", "ウウ", "ううっ", "かー", "ぐわー", "違", "タ", "ッ", "ニヒヒ",
        )

        const val NumeralKanji = "一二三四五六七八九十百千〇零"

        val ExcludedMisparses: Set<WordForm> = listOf(
            1291070 to 1, 1587980 to 1, 1443970 to 5, 2029660 to 0, 1177490 to 5, 2029000 to 1,
            1244950 to 1, 1243940 to 1, 2747970 to 1, 2029680 to 0, 1193570 to 6, 1796500 to 2,
            1811220 to 1, 2654270 to 0, 2269410 to 1, 2439040 to 3, 2861095 to 0, 2836250 to 0,
            1595910 to 4, 2577750 to 0, 1365520 to 1, 1310720 to 1, 1528180 to 1, 2866457 to 1,
            2394370 to 4, 1203250 to 2, 1537250 to 2, 2783750 to 1, 2654250 to 0, 2609820 to 1,
            1333240 to 2, 2035220 to 2, 5616612 to 5, 2249020 to 1, 2783700 to 1,
            2411420 to 0, 1604890 to 2, 2602280 to 1, 1407450 to 1, 1595120 to 1, 2083370 to 1,
            2862482 to 0, 2849996 to 0, 1266970 to 2, 2574180 to 2, 2574180 to 1, 1550770 to 1,
            5626489 to 28, 5045509 to 3, 2029780 to 0, 5430309 to 1, 1496170 to 2, 2564800 to 1,
            2026870 to 1, 1585310 to 4, 1585310 to 5, 2252690 to 1, 2835861 to 0, 1223130 to 1,
            1246880 to 1, 1246880 to 2, 1461140 to 8, 1461140 to 6, 2029700 to 0, 2594040 to 2,
            1324950 to 1, 1949190 to 1, 1344210 to 1, 2029730 to 0, 5612068 to 1, 1370270 to 3, 1581200 to 2, 1332670 to 2,
            1150090 to 1, 1533340 to 3, 5050910 to 0, 2406530 to 0, 1243650 to 2, 1158500 to 1, 2759530 to 0,
            1689970 to 3, 5257597 to 0, 1446210 to 2, 2416380 to 1, 1244220 to 1,
            1578010 to 2, 2028930 to 1, 2028930 to 2, 1579350 to 6, 2821500 to 2, 2821500 to 3,
            1592150 to 2, 1467040 to 6, 1311350 to 1, 1175280 to 1, 1578150 to 4, 2029650 to 0,
            1154770 to 1, 1401940 to 2, 2264280 to 0, 2264280 to 1, 1323350 to 2, 1950890 to 2,
            1429010 to 1, 2871946 to 0, 2871946 to 1, 2872080 to 0, 2872080 to 1,
            1583240 to 5, 2619520 to 0, 1319210 to 8,
            2545990 to 1, 1575020 to 2, 1537760 to 2, 1485770 to 1, 2029740 to 0, 1753980 to 1, 2847163 to 1,
        ).mapTo(HashSet()) { WordForm(it.first, it.second) }

        val ArchaicPosTypes: Set<String> = hashSetOf(
            "v2a-s", "v2b-k", "v2b-s", "v2d-k", "v2d-s", "v2g-k", "v2g-s",
            "v2h-k", "v2h-s", "v2k-k", "v2k-s", "v2m-k", "v2m-s", "v2n-s",
            "v2r-k", "v2r-s", "v2s-s", "v2t-k", "v2t-s", "v2w-s", "v2y-k",
            "v2y-s", "v2z-s",
            "v4b", "v4g", "v4h", "v4k", "v4m", "v4n", "v4r", "v4s", "v4t",
            "adj-kari", "adj-ku", "adj-shiku",
        )

        val ClassicalMarkerSurfaces: Set<String> = hashSetOf(
            "けり", "けれ",
            "べし", "べく",
            "ごとし", "ごとく", "ごとき",
            "まほし", "まほしく",
            "たまふ", "たまへ", "たまひ",
            "汝", "なんじ",
        )

        val PersonHonorifics: Set<String> =
            TransitionRuleSets.HonorificSuffixes + setOf("たん", "先生", "課長", "部長", "姉さん", "兄さん")

        val ParticleExpressionOpeners: Set<String> = hashSetOf("しか")

        val LexicalizedAdverbPairs: Set<String> = hashSetOf("フルに", "無性に", "意地でも", "絶対に", "徐々に")

        val NounCompoundExclusions: Set<String> = hashSetOf("おつもり", "ものたち", "雪の下")

        val ExpressionExclusions: Set<String> = hashSetOf(
            "このように", "そのように", "あのように", "どのように", "のように",
            "この様に", "その様に", "あの様に", "どの様に", "の様に",
            "何だと", "なんだと",
            "それが", "それは", "これが", "これは", "あれが", "あれは",
            "虫を殺す", "むしをころす", "虫を殺し", "むしをころし",
            "ことを好む", "事を好む", "ことをこのむ",
            "男を知る", "男を知って", "男を知った", "男を知ってる", "男を知っている",
            "男を知らない", "男を知り",
        )

        val TwoTokenExpressionWhitelist: Set<String> = hashSetOf(
            "どちらも", "どっちも", "いつでも", "何時でも", "一人で", "ひとりで", "独りで",
            "ものか", "もんか", "たまるか", "堪るか", "それとも", "至るまで", "いたるまで",
            "史上初", "綺麗さっぱり", "きれいさっぱり", "とはいえ", "とは言え", "あいよ", "いいや",
        )

        val TwoTokenNounVerbIdioms: Map<Pair<String, String>, String> = mapOf(
            ("カマ" to "かける") to "カマをかける",
            ("かま" to "かける") to "かまをかける",
            ("鎌" to "かける") to "鎌をかける",
            ("鎌" to "掛ける") to "鎌を掛ける",
        )

        val ExpressionExclusionHashes: Set<Long> = ExpressionExclusions.mapTo(HashSet(), ::hiraRollingHash)
        val TwoTokenExpressionWhitelistHashes: Set<Long> = TwoTokenExpressionWhitelist.mapTo(HashSet(), ::hiraRollingHash)

        val HonorificExclusions: Set<String> = hashSetOf(
            "うさぎ", "ウサギ", "兎",
            "くま", "クマ", "熊",
            "たぬき", "タヌキ", "狸",
            "きつね", "キツネ", "狐",
            "さる", "サル", "猿",
            "つる", "ツル", "鶴",
            "かめ", "カメ", "亀",
            "ねずみ", "ネズミ", "鼠",
        )
    }
}
