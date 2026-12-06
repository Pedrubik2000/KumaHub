package kumahub.jiten

private val HourPins: Map<String, Pair<Int, String>> = hashMapOf(
    "二時" to (2612170 to "ニジ"),
    "三時" to (1300520 to "サンジ"),
    "四時" to (1307230 to "ヨジ"),
    "五時" to (2845367 to "ゴジ"),
    "六時" to (2583620 to "ロクジ"),
    "七時" to (2845363 to "シチジ"),
    "八時" to (2845368 to "ハチジ"),
    "九時" to (2845349 to "クジ"),
    "十時" to (2845369 to "ジュウジ"),
    "十一時" to (2845370 to "ジュウイチジ"),
    "十二時" to (1334960 to "ジュウニジ"),
    "零時" to (1557690 to "レイジ"),
)

private val TemporalDurationPins: Map<String, Pair<Int, Int>> = hashMapOf(
    "一分" to (1166290 to 1),
    "１分" to (1166290 to 0),
    "十分" to (1335070 to 1),
    "１０分" to (1335070 to 0),
    "五分" to (2039350 to 1),
    "５分" to (2039350 to 0),
    "二分" to (2219180 to 1),
    "２分" to (2219180 to 0),
    "三分" to (1814040 to 1),
    "３分" to (1814040 to 0),
    "四分" to (2863218 to 1),
    "４分" to (2863218 to 0),
    "六分" to (2056150 to 1),
    "６分" to (2056150 to 0),
    "七分" to (2864067 to 1),
    "７分" to (2864067 to 0),
    "何分" to (1189320 to 0),
    "三十日" to (1300670 to 1),
    "一月" to (1162130 to 0),
)

private val TemporalAnchorTexts: Set<String> =
    hashSetOf("前", "後", "間", "ぐらい", "くらい", "ほど", "経つ", "経った", "経って", "待っ")

private fun isNumericSurface(text: String?): Boolean {
    if (text.isNullOrEmpty()) return false
    var i = if (text[0] == '第' || text[0] == '何' || text[0] == '数') 1 else 0
    if (i == text.length) return text[0] == '何' || text[0] == '数'
    while (i < text.length) {
        if (!JapaneseTextHelper.isNumeralChar(text[i])) return false
        i++
    }
    return true
}

internal fun applyCounterPins(wordInfos: MutableList<WordInfo>, i: Int) {
    val word = wordInfos[i]

    if (word.text == "つ" && word.partOfSpeech == PartOfSpeech.Suffix) word.partOfSpeech = PartOfSpeech.Counter

    if (word.partOfSpeech == PartOfSpeech.Suffix && word.hasPartOfSpeechSection(PartOfSpeechSection.Counter))
        word.partOfSpeech = PartOfSpeech.Counter

    if (word.text == "人" && word.partOfSpeech == PartOfSpeech.Suffix && i > 0 && isNumeralToken(wordInfos[i - 1]))
        word.partOfSpeech = PartOfSpeech.Counter

    if (word.text == "度" && word.preMatchedWordId == null && i > 0 && isNumericSurface(wordInfos[i - 1].text)) {
        word.preMatchedWordId = 1445160
        word.preMatchedReadingIndex = 0
    }

    if (word.text == "色" && word.partOfSpeech == PartOfSpeech.Suffix && !(i > 0 && isNumeralToken(wordInfos[i - 1])))
        word.partOfSpeech = PartOfSpeech.Noun

    if (word.text == "いつ" && word.partOfSpeech == PartOfSpeech.Noun &&
        word.partOfSpeechSection1 == PartOfSpeechSection.Numeral)
        word.partOfSpeech = PartOfSpeech.Pronoun

    if (word.text == "重" && word.partOfSpeech == PartOfSpeech.Counter && i + 1 < wordInfos.size &&
        (wordInfos[i + 1].partOfSpeech == PartOfSpeech.Noun || wordInfos[i + 1].partOfSpeech == PartOfSpeech.CommonNoun)) {
        word.partOfSpeech = PartOfSpeech.Prefix
        word.reading = "ジュウ"
        word.dictionaryForm = "重"
        word.normalizedForm = "重"
        word.preMatchedWordId = 2108240
    }

    if (word.text == "め" && word.partOfSpeech == PartOfSpeech.Suffix && i > 0) {
        fun startsWithNumber(t: String) = t.isNotEmpty() && JapaneseTextHelper.isNumeralChar(t[0])
        fun isNumeral(w: WordInfo) =
            isNumeralToken(w) || w.hasPartOfSpeechSection(PartOfSpeechSection.Amount) || startsWithNumber(w.text)

        val prevCtr = wordInfos[i - 1]
        val prevIsCounterLike = prevCtr.partOfSpeech == PartOfSpeech.Counter ||
            prevCtr.hasPartOfSpeechSection(PartOfSpeechSection.Counter) ||
            prevCtr.hasPartOfSpeechSection(PartOfSpeechSection.PossibleCounterWord)
        val fusedAmount = prevCtr.partOfSpeech in setOf(PartOfSpeech.Noun, PartOfSpeech.CommonNoun, PartOfSpeech.Counter, PartOfSpeech.Numeral) &&
            startsWithNumber(prevCtr.text) && prevCtr.text.length > 1
        val counterAfterNumber = prevIsCounterLike && i > 1 && isNumeral(wordInfos[i - 2])
        if (fusedAmount || counterAfterNumber) pinOrdinalMe(word)
    }

    if (word.text == "目" && word.partOfSpeech == PartOfSpeech.Suffix && i > 0 &&
        wordInfos[i - 1].text.endsWith("つ") && wordInfos[i - 1].text.length > 1 &&
        takesOrdinalMeAfterTsu(wordInfos[i - 1].text[0]))
        pinOrdinalMe(word)
}

internal fun MorphologicalAnalyser.fixNumeralReadings(wordInfos: MutableList<WordInfo>, index: Int): Int {
    var i = index
    val word = wordInfos[i]

    if (word.text == "後" && word.reading == "ゴ" && i + 1 < wordInfos.size &&
        (isNumeralToken(wordInfos[i + 1]) || wordInfos[i + 1].text.startsWith("もう") ||
            wordInfos[i + 1].text in setOf("少し", "すこし", "ちょっと", "わずか")))
        word.reading = "アト"

    if (word.text == "項" && word.reading == "コウ" && i > 0 && isNumeralToken(wordInfos[i - 1]))
        word.preMatchedWordId = 1282980

    if (word.text == "体" && word.reading == "タイ" && i > 0 && i + 1 < wordInfos.size &&
        (wordInfos[i - 1].text == "何" || isNumeralToken(wordInfos[i - 1])) && wordInfos[i + 1].text == "目")
        word.preMatchedWordId = 1409150

    if (word.preMatchedWordId == null &&
        (TemporalDurationPins.containsKey(word.text) || word.text == "分" || word.text == "日" || word.text == "月")) {
        var anchorIdx = i + 1
        while (anchorIdx < wordInfos.size && wordInfos[anchorIdx].partOfSpeech == PartOfSpeech.BlankSpace) anchorIdx++
        val anchored = anchorIdx < wordInfos.size &&
            (wordInfos[anchorIdx].text in TemporalAnchorTexts ||
                wordInfos[anchorIdx].text.startsWith("待っ") || wordInfos[anchorIdx].text.startsWith("経っ"))
        if (anchored) {
            val durationPin = TemporalDurationPins[word.text]
            if (durationPin != null) {
                word.preMatchedWordId = durationPin.first
                word.preMatchedReadingIndex = durationPin.second
            } else if ((word.text == "分" || word.text == "日" || word.text == "月") && i > 0) {
                val pairPin = TemporalDurationPins[wordInfos[i - 1].text + word.text]
                if (pairPin != null) {
                    absorbPreviousNumeral(wordInfos, i, wordInfos[i - 1].reading + word.reading, pairPin.first)
                    word.preMatchedReadingIndex = pairPin.second
                    i--
                }
            }
        }
    }

    if (word.text == "時" && word.reading == "ジ" && word.preMatchedWordId == null && i > 0) {
        val hourPin = HourPins[wordInfos[i - 1].text + "時"]
        if (hourPin != null) {
            absorbPreviousNumeral(wordInfos, i, hourPin.second, hourPin.first)
            i--
        }
    }

    if (word.preMatchedWordId == null && word.text.length >= 2 && word.text.endsWith('分') &&
        word.text.dropLast(1).all(JapaneseTextHelper::isNumeralChar) &&
        i + 2 < wordInfos.size && wordInfos[i + 1].text == "の" &&
        wordInfos[i + 2].text.isNotEmpty() && JapaneseTextHelper.isNumeralChar(wordInfos[i + 2].text[0]) &&
        hasNonNameCompoundLookup?.invoke(word.text + "の" + wordInfos[i + 2].text) != true) {
        val numeralText = word.text.dropLast(1)
        val reading = word.reading
        val numeralReading = when {
            reading.endsWith("ブン") -> reading.dropLast(2)
            reading.endsWith("プン") || reading.endsWith("フン") -> reading.dropLast(2)
            else -> ""
        }
        val numeral = word.copy().apply {
            text = numeralText
            dictionaryForm = numeralText
            normalizedForm = numeralText
            this.reading = numeralReading
            endOffset = if (word.startOffset >= 0) word.startOffset + numeralText.length else -1
            partOfSpeech = PartOfSpeech.Noun
        }
        word.text = "分"
        word.dictionaryForm = "分"
        word.normalizedForm = "分"
        word.startOffset = numeral.endOffset
        pinFractionBun(word)
        wordInfos.add(i, numeral)
        i++
    }

    if (word.text == "分" && word.preMatchedWordId == null && i > 0 && i + 2 < wordInfos.size &&
        wordInfos[i - 1].text.isNotEmpty() && wordInfos[i - 1].text.all(JapaneseTextHelper::isNumeralChar) &&
        wordInfos[i + 1].text == "の" &&
        wordInfos[i + 2].text.isNotEmpty() && JapaneseTextHelper.isNumeralChar(wordInfos[i + 2].text[0]) &&
        hasNonNameCompoundLookup?.invoke(wordInfos[i - 1].text + "分の" + wordInfos[i + 2].text) != true)
        pinFractionBun(word)

    return i
}

private fun pinOrdinalMe(word: WordInfo) {
    word.dictionaryForm = "目"
    word.normalizedForm = "目"
    word.preMatchedWordId = 1604890
    word.preMatchedReadingIndex = 0
    word.hardPinned = true
}

private fun pinFractionBun(word: WordInfo) {
    word.reading = "ブン"
    word.preMatchedWordId = 1502860
    word.hardPinned = true
}

private fun absorbPreviousNumeral(wordInfos: MutableList<WordInfo>, i: Int, reading: String, wordId: Int) {
    val word = wordInfos[i]
    val numeral = wordInfos[i - 1]
    word.text = numeral.text + word.text
    word.reading = reading
    word.startOffset = numeral.startOffset
    word.partOfSpeech = PartOfSpeech.Noun
    word.dictionaryForm = word.text
    word.normalizedForm = word.text
    word.preMatchedWordId = wordId
    wordInfos.removeAt(i - 1)
}

internal fun isNumeralToken(w: WordInfo): Boolean =
    w.partOfSpeech == PartOfSpeech.Numeral || w.hasPartOfSpeechSection(PartOfSpeechSection.Numeral)

internal fun takesOrdinalMeAfterTsu(c: Char): Boolean =
    c != '一' && c != '二' && c != '１' && c != '２' && JapaneseTextHelper.isNumeralChar(c)
