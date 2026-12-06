package kumahub.jiten

class DeckWord(
    var wordId: Int = 0,
    var originalText: String = "",
    var readingIndex: Int = 0,
    var occurrences: Int = 0,
    var partsOfSpeech: MutableList<PartOfSpeech> = ArrayList(),
    var origin: WordOrigin = WordOrigin.Unknown,
    var sudachiReading: String = "",
    var sudachiPartOfSpeech: PartOfSpeech = PartOfSpeech.Unknown,
    var cachedMargin: Int? = null,
    conjugations: List<String> = emptyList(),
) {
    private var conjugationList: MutableList<String> = ArrayList(conjugations)

    var conjugations: List<String>
        get() = ArrayList(conjugationList)
        set(value) { conjugationList = ArrayList(value) }

    val lastConjugation: String? get() = conjugationList.lastOrNull()

    val conjugationCount: Int get() = conjugationList.size

    fun copyConjugationsFrom(source: DeckWord) {
        conjugationList = ArrayList(source.conjugationList)
    }

    fun clone(): DeckWord = DeckWord(wordId, originalText, readingIndex, occurrences, ArrayList(partsOfSpeech), origin,
        sudachiReading, sudachiPartOfSpeech, cachedMargin, conjugationList)

    override fun toString() = "DeckWord($wordId/$readingIndex '$originalText')"
}
