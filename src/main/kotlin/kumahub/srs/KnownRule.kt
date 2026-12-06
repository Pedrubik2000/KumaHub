package kumahub.srs

object KnownRule {
    const val KNOWN_WORDS = "known_words"
    const val SHARED_WORDS = "shared_words"
    const val JITEN_WORDS = "jiten_words"
    const val ANKI_WORDS = "anki_words"
    const val MARKED_WORDS = "marked_words"
    const val MY_MARKS = "my_marks"

    private val LAYERS = listOf(KNOWN_WORDS to "entry", JITEN_WORDS to "entry", MARKED_WORDS to "word", ANKI_WORDS to "entry")

    const val UNKNOWN = "SELECT word FROM $MY_MARKS WHERE known = 0"
    private val UNION = LAYERS.joinToString(" UNION ") { (t, c) -> "SELECT $c FROM $t" }

    val ALL = "SELECT entry FROM ($UNION) WHERE entry NOT IN ($UNKNOWN)"

    val ONE = "SELECT (" + LAYERS.joinToString(" OR ") { (t, c) -> "EXISTS(SELECT 1 FROM $t WHERE $c = ?)" } +
        ") AND NOT EXISTS(SELECT 1 FROM $MY_MARKS WHERE word = ? AND known = 0)"
    val ARGS = LAYERS.size + 1

    fun layers(unknown: Set<String>, read: (String, String) -> Set<String>): List<Set<String>> {
        val seen = HashSet<String>()
        return LAYERS.map { (t, c) -> read(t, c).mapTo(HashSet()) { it.substringBefore('\t') }.apply { removeAll(unknown); removeAll(seen); seen += this } }
    }
}
