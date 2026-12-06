package kumahub.srs

/**
 * "Is this word known?", defined once: the tables [Srs] keeps the known words in, and the rule over them.
 * Rule: a key is known when ANY layer holds it, unless this device marked it unknown (`my_marks.known = 0`): marked unknown wins over every layer.
 * Layer order (kumapie's list, Jiten, marks, kuma3 / Anki) only decides which layer a word is COUNTED in ([layers]); it never changes whether it is known.
 * Two forms of the rule, deliberately not identical:
 *  - SQL ([ONE], [ALL]): membership by the exact key, so `猫<TAB>ねこ` and `猫` are two entries; the unknown mark must match the exact key too.
 *  - Sets ([layers]): counting by the bare spelling (a reviewed card is in the list twice: one word), the unknown mark removes the bare spelling.
 * `shared_words` is not a layer: it is the list shared through the hub (see [Srs.takeShared]).
 */
object KnownRule {
    const val KNOWN_WORDS = "known_words"
    const val SHARED_WORDS = "shared_words"
    const val JITEN_WORDS = "jiten_words"
    const val ANKI_WORDS = "anki_words"
    const val MARKED_WORDS = "marked_words"
    const val MY_MARKS = "my_marks"

    /** (table, key column) in counting order. */
    private val LAYERS = listOf(KNOWN_WORDS to "entry", JITEN_WORDS to "entry", MARKED_WORDS to "word", ANKI_WORDS to "entry")

    /** Words marked unknown on this device. */
    const val UNKNOWN = "SELECT word FROM $MY_MARKS WHERE known = 0"
    private val UNION = LAYERS.joinToString(" UNION ") { (t, c) -> "SELECT $c FROM $t" }

    /** Every known key: a layer holds it and it is not marked unknown here. */
    val ALL = "SELECT entry FROM ($UNION) WHERE entry NOT IN ($UNKNOWN)"

    /** One key (the hot path: bind it [ARGS] times) by one EXISTS per layer. */
    val ONE = "SELECT (" + LAYERS.joinToString(" OR ") { (t, c) -> "EXISTS(SELECT 1 FROM $t WHERE $c = ?)" } +
        ") AND NOT EXISTS(SELECT 1 FROM $MY_MARKS WHERE word = ? AND known = 0)"
    val ARGS = LAYERS.size + 1

    /** Each layer's words once, in order: a word is counted in the first layer holding it; [unknown] words are in none. [read] = table, column -> its values. */
    fun layers(unknown: Set<String>, read: (String, String) -> Set<String>): List<Set<String>> {
        val seen = HashSet<String>()
        return LAYERS.map { (t, c) -> read(t, c).mapTo(HashSet()) { it.substringBefore('\t') }.apply { removeAll(unknown); removeAll(seen); seen += this } }
    }
}
