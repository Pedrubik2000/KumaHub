package kumahub.jiten

internal object AdjacentWordScorer {
    data class AdjacentContext(
        val prevMask: Int,
        val hasPrev: Boolean,
        val prevText: String?,
        val nextMask: Int,
        val hasNext: Boolean,
        val nextText: String?,
        val applicableRuleMask: Long,
    ) {
        companion object {
            fun create(prevPOS: List<PartOfSpeech>?, prevText: String?, nextPOS: List<PartOfSpeech>?, nextText: String?): AdjacentContext {
                var prevMask = if (prevPOS != null) PosMask.fromList(prevPOS) else 0
                val hasPrev = prevPOS != null
                val nextMask = if (nextPOS != null) PosMask.fromList(nextPOS) else 0
                val hasNext = nextPOS != null

                if (hasPrev && isNumericSurface(prevText)) prevMask = prevMask or PosMask.Numeral

                val applicable = TransitionRuleEngine.computeContextApplicableMask(prevMask, hasPrev, prevText, nextMask, hasNext, nextText)
                return AdjacentContext(prevMask, hasPrev, prevText, nextMask, hasNext, nextText, applicable)
            }
        }
    }

    fun isNumericSurface(text: String?): Boolean {
        if (text.isNullOrEmpty()) return false
        var i = if (text[0] == '第' || text[0] == '何' || text[0] == '数') 1 else 0
        if (i == text.length) return text[0] == '何' || text[0] == '数'
        while (i < text.length) {
            if (!JapaneseTextHelper.isNumeralChar(text[i])) return false
            i++
        }
        return true
    }

    fun calculateContextBonus(candidate: FormCandidate, context: AdjacentContext, rulesMatched: MutableList<String>? = null): Int {
        val window = ScoringWindow(candidate, context.prevMask, context.hasPrev, context.prevText, context.nextMask,
            context.hasNext, context.nextText)
        return TransitionRuleEngine.evaluateSoftRules(window, context.applicableRuleMask, rulesMatched)
    }
}

internal object FuriganaHintScorer {
    fun score(candidate: FormCandidate, hintHiragana: String?): Int {
        if (hintHiragana == null) return 0
        for (form in candidate.word.forms) {
            if (form.formType != JmDictFormType.KanaForm) continue
            if (KanaScoringHelpers.toNormalizedHiragana(form.text, convertLongVowelMark = false) == hintHiragana) return 500
        }
        return 0
    }
}

internal object PriorityOverrides {
    private val WordLevelJitenIds = hashSetOf(
        1204860,
        1300520,
        1545300,
        1922120,
        2579880,
        1571330,
        1709300,
        1467400,
    )

    private val FormLevelJitenIds = hashSetOf(
        WordForm(1168660, 4),
        WordForm(1313580, 2),
        WordForm(1495740, 2),
        WordForm(1508300, 2),
        WordForm(1593500, 2),
        WordForm(2013900, 4),
        WordForm(1529560, 1),
    )

    fun apply(word: JmDictWord) {
        if (word.wordId in WordLevelJitenIds) {
            val pri = word.priorities ?: emptyList()
            if ("jiten" !in pri) word.priorities = pri + "jiten"
        }
        for (form in word.forms) {
            if (WordForm(word.wordId, form.readingIndex) !in FormLevelJitenIds) continue
            val pri = form.priorities ?: emptyList()
            if ("jiten" !in pri) form.priorities = pri + "jiten"
        }
    }

    fun applyAll(words: Iterable<JmDictWord>) = words.forEach(::apply)
}

internal object ScoringPolicy {
    const val PosIncompatiblePenalty = 15
    const val LowConfidenceThreshold = 15
    const val HighConfidenceThreshold = 40

    fun isHighConfidence(margin: Int?) = margin != null && margin >= HighConfidenceThreshold
    fun isLowConfidence(margin: Int?) = margin != null && margin < LowConfidenceThreshold

    fun effectiveScore(c: FormCandidate) = c.totalScore - if (c.isPosIncompatibleDirectSurface) PosIncompatiblePenalty else 0
}

internal object WordFrequencyPriors {
    @Volatile var current: Map<Int, Double>? = null

    private const val MinRatio = 10.0
    private const val MinChallengerFrequency = 1e-6
    private const val MaxScoreGap = 20

    fun apply(best: FormCandidate, allCandidates: List<FormCandidate>, context: FormScoringContext): FormCandidate? {
        val frequencies = current ?: return null

        if (!context.isKanaSurface) return null

        if (context.surface != best.form.text || !best.deconjForm?.process.isNullOrEmpty()) return null

        val bestFrequency = frequencies[best.word.wordId] ?: return null

        if (KanaScoringHelpers.isInflectableVerbOrAdj(best.word.partsOfSpeech)) return null

        val bestEffective = ScoringPolicy.effectiveScore(best)

        var challenger: FormCandidate? = null
        var challengerFrequency = 0.0

        for (candidate in allCandidates) {
            if (candidate.word.wordId == best.word.wordId) continue
            if (context.surface != candidate.form.text) continue
            if (!candidate.deconjForm?.process.isNullOrEmpty()) continue
            if (candidate.isPosIncompatibleDirectSurface && !best.isPosIncompatibleDirectSurface) continue

            val frequency = frequencies[candidate.word.wordId] ?: continue
            if (frequency < MinChallengerFrequency || frequency < bestFrequency * MinRatio) continue

            if (bestEffective - ScoringPolicy.effectiveScore(candidate) > MaxScoreGap) continue

            if (KanaScoringHelpers.isInflectableVerbOrAdj(candidate.word.partsOfSpeech)) continue

            if (hasBoundMorphemeTag(candidate.word)) continue

            if (!matchesPrimaryKanaForm(candidate)) continue

            if (challenger == null || frequency > challengerFrequency ||
                (frequency == challengerFrequency && candidate.totalScore > challenger.totalScore)) {
                challenger = candidate
                challengerFrequency = frequency
            }
        }
        return challenger
    }

    private fun hasBoundMorphemeTag(word: JmDictWord) = word.partsOfSpeech.any {
        it == "suf" || it == "n-suf" || it == "pref" || it == "n-pref" || it == "aux" || it == "aux-v" || it == "aux-adj" ||
            it == "prt" || it == "ctr"
    }

    private fun matchesPrimaryKanaForm(candidate: FormCandidate): Boolean {
        for (form in candidate.word.forms) {
            if (form.formType != JmDictFormType.KanaForm) continue
            return KanaScoringHelpers.toNormalizedHiragana(form.text, convertLongVowelMark = false) == candidate.formTextHiragana
        }
        return false
    }
}

internal object RubyPriorsScorer {
    @Suppress("UNUSED_PARAMETER")
    fun score(candidate: FormCandidate, context: FormScoringContext): Int = 0

    @Suppress("UNUSED_PARAMETER")
    fun scoreWithContext(
        candidate: FormCandidate, context: FormScoringContext, leftDictForm: String?, rightDictForm: String?,
        left2DictForm: String? = null, right2DictForm: String? = null,
    ): Int = 0
}
