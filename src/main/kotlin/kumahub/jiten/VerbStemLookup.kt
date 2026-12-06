package kumahub.jiten

internal data class VerbStem(val wordId: Int, val dictionaryForm: String)

internal object VerbStemLookup {
    fun find(surface: String, reading: String, lexicon: JitenLexicon): VerbStem? {
        if (surface.length < 2 || !JapaneseTextHelper.isHiragana(surface[surface.length - 1]) ||
            surface.none(JapaneseTextHelper::isKanji)) return null

        val readingHira = if (reading.isEmpty()) null else KanaConverter.toHiragana(reading, convertLongVowelMark = false)

        var best: VerbStem? = null
        var bestRank = Int.MAX_VALUE

        fun consider(dictForm: String?, readingDictForm: String?) {
            if (dictForm == null) return
            val ids = lexicon.lookup(dictForm) ?: return

            var readingIds: IntArray? = null
            if (readingHira != null) {
                readingIds = readingDictForm?.let(lexicon::lookup) ?: return
            }

            for (id in ids) {
                if (readingIds != null && id !in readingIds) continue
                if (!lexicon.hasPos(id, PartOfSpeech.Verb)) continue
                val rank = lexicon.wordFrequencyRank(id) ?: (Int.MAX_VALUE - 1)
                if (rank < bestRank) {
                    bestRank = rank
                    best = VerbStem(id, dictForm)
                }
            }
        }

        consider(tryGodanDictForm(surface), readingHira?.let(::tryGodanDictForm))
        consider(surface + "る", readingHira?.let { it + "る" })
        return best
    }

    fun pin(word: WordInfo, verb: VerbStem) {
        word.partOfSpeech = PartOfSpeech.Verb
        word.dictionaryForm = verb.dictionaryForm
        word.normalizedForm = verb.dictionaryForm
        word.preMatchedWordId = verb.wordId
        word.preMatchedCandidateWordIds = null
        word.preMatchedConjugations = mutableListOf("(infinitive)")
    }
}
