package kumahub.srs

object AnkiKnown {
    const val KNOWN_DAYS = 7.0
    const val TAG = "known-manually"

    data class Note(val id: Long, val word: String, val tags: String)

    data class Card(val noteId: Long, val stabilityDays: Double?, val intervalDays: Int?)

    private const val MAX_WORD = 15
    private val RT = Regex("""(?is)<(rt|rp)\b[^>]*>.*?</\1>""")
    private val SENTENCE = Regex("""[。、！？!?「」『』…,;]""")

    fun surface(field: String): String? {
        val bare = field.replace(RT, "")
        val s = WordKey.japaneseKeys(bare).getOrNull(1) ?: return null
        return s.takeIf { it.length <= MAX_WORD && !SENTENCE.containsMatchIn(it) }
    }

    val DAY_CHOICES = listOf(1, 3, 7, 21, 30)

    private val WORD_FIELDS = setOf("expression", "word", "vocab", "vocabulary", "front", "target", "単語", "語彙")

    fun wordFieldIndex(fieldNames: List<String>, sortIndex: Int?, mapped: String? = null): Int {
        mapped?.let { m -> fieldNames.indexOf(m).takeIf { it >= 0 }?.let { return it } }
        fieldNames.indexOfFirst { it.trim().lowercase() in WORD_FIELDS }.takeIf { it >= 0 }?.let { return it }
        return sortIndex?.takeIf { it in fieldNames.indices } ?: 0
    }

    private fun days(c: Card): Double = c.stabilityDays ?: c.intervalDays?.toDouble()?.coerceAtLeast(0.0) ?: 0.0

    fun words(notes: List<Note>, cards: List<Card>, minDays: Double = KNOWN_DAYS): Set<String> {
        val best = HashMap<Long, Double>()
        for (c in cards) best.merge(c.noteId, days(c), ::maxOf)
        val out = HashSet<String>()
        for (n in notes) {
            val w = surface(n.word) ?: continue
            if (n.tags.split(' ').any { it.equals(TAG, ignoreCase = true) } || (best[n.id] ?: 0.0) >= minDays) out += w
        }
        return out
    }
}
