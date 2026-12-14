package kumahub.words

object AnkiKnown {
    const val DEFAULT_DAYS = 21
    const val KNOWN_MANUALLY = "_card-status::i+0-manually"

    fun clause(days: Int): String = "(prop:ivl>=${days.coerceAtLeast(1)} or \"tag:$KNOWN_MANUALLY\")"
}
