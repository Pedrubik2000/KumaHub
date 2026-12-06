package kumahub.jiten

data class SentenceWord(val word: WordInfo, val position: Int, val length: Int)

class SentenceInfo(var text: String) {
    val words: MutableList<SentenceWord> = ArrayList()
}
