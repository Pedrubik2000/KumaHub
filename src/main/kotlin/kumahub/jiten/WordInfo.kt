package kumahub.jiten

import com.worksap.nlp.sudachi.Morpheme

data class WordForm(val wordId: Int, val readingIndex: Int)

class WordInfo() {
    var text: String = ""
    var startOffset: Int = -1
    var endOffset: Int = -1
    var partOfSpeech: PartOfSpeech = PartOfSpeech.Unknown
    var partOfSpeechSection1: PartOfSpeechSection = PartOfSpeechSection.None
    var partOfSpeechSection2: PartOfSpeechSection = PartOfSpeechSection.None
    var partOfSpeechSection3: PartOfSpeechSection = PartOfSpeechSection.None
    var normalizedForm: String = ""
    var dictionaryForm: String = ""
    var reading: String = ""
    var isInvalid: Boolean = false
    var isPersonNameContext: Boolean = false
    var preMatchedWordId: Int? = null
    var preMatchedReadingIndex: Int? = null
    var preMatchedConjugations: MutableList<String>? = null
    var preMatchedCandidateWordIds: MutableList<Int>? = null
    var isImperative: Boolean = false

    var isSlurredNegative: Boolean = false

    var wasReclassifiedFromSuffix: Boolean = false
    var isMergedInflection: Boolean = false
    var resolvedWordId: Int? = null

    var keptForm: WordForm? = null

    var isKanaExclamation: Boolean = false

    var isKatakanaNounSurface: Boolean = false

    var pinnedByRewriteRule: Boolean = false

    var hardPinned: Boolean = false

    var sudachiBoundaryMargin: Int? = null

    fun copy(): WordInfo {
        val o = this
        return WordInfo().apply {
            text = o.text
            startOffset = o.startOffset
            endOffset = o.endOffset
            partOfSpeech = o.partOfSpeech
            partOfSpeechSection1 = o.partOfSpeechSection1
            partOfSpeechSection2 = o.partOfSpeechSection2
            partOfSpeechSection3 = o.partOfSpeechSection3
            normalizedForm = o.normalizedForm
            dictionaryForm = o.dictionaryForm
            reading = o.reading
            isInvalid = o.isInvalid
            isPersonNameContext = o.isPersonNameContext
            preMatchedWordId = o.preMatchedWordId
            preMatchedReadingIndex = o.preMatchedReadingIndex
            preMatchedConjugations = o.preMatchedConjugations?.toMutableList()
            preMatchedCandidateWordIds = o.preMatchedCandidateWordIds?.toMutableList()
            isImperative = o.isImperative
            isSlurredNegative = o.isSlurredNegative
            wasReclassifiedFromSuffix = o.wasReclassifiedFromSuffix
            isMergedInflection = o.isMergedInflection
            resolvedWordId = o.resolvedWordId
            keptForm = o.keptForm
            sudachiBoundaryMargin = o.sudachiBoundaryMargin
            isKanaExclamation = o.isKanaExclamation
            isKatakanaNounSurface = o.isKatakanaNounSurface
            pinnedByRewriteRule = o.pinnedByRewriteRule
            hardPinned = o.hardPinned
        }
    }

    fun hasPartOfSpeechSection(section: PartOfSpeechSection) =
        partOfSpeechSection1 == section || partOfSpeechSection2 == section || partOfSpeechSection3 == section

    companion object {
        fun fromSudachi(m: Morpheme, startOffset: Int = m.begin(), endOffset: Int = m.end()): WordInfo {
            val pos = m.partOfSpeech()
            return WordInfo().apply {
                text = m.surface()
                this.startOffset = startOffset
                this.endOffset = endOffset
                partOfSpeech = PosMapper.fromAny(pos[0])
                partOfSpeechSection1 = pos.getOrNull(1)?.toPartOfSpeechSection() ?: PartOfSpeechSection.None
                partOfSpeechSection2 = pos.getOrNull(2)?.toPartOfSpeechSection() ?: PartOfSpeechSection.None
                partOfSpeechSection3 = pos.getOrNull(3)?.toPartOfSpeechSection() ?: PartOfSpeechSection.None
                normalizedForm = m.normalizedForm()
                dictionaryForm = m.dictionaryForm()
                reading = m.readingForm()
                isImperative = pos.getOrNull(5) == "命令形"
            }
        }
    }
}
