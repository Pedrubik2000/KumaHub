package kumahub.srs

object CardDelete {
    fun tags(tags: String): String = (tags.split(' ').filter { it.isNotEmpty() && it != Srs.DELETED } + Srs.DELETED).joinToString(" ")

    fun deleted(c: Srs.Card): Boolean = Srs.DELETED in c.tags.split(' ')

    fun delete(srs: Srs, card: Long, now: Long = System.currentTimeMillis()): Srs.Card? {
        val c = srs.card(card) ?: return null
        srs.db.query("SELECT id FROM cards WHERE note = ?", arrayOf("${c.note}")) { it.long(0) }
            .mapNotNull(srs::card).filterNot(::deleted)
            .forEach { srs.updateCard(it.id, it.word, it.sentence, it.meaning, it.fields, tags(it.tags), now) }
        return c
    }
}
