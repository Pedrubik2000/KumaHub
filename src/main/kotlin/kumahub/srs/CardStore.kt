package kumahub.srs

fun Srs.outboxCards(): List<Srs.Card> =
    db.query("SELECT ${Srs.CARD_COLS} FROM cards WHERE id IN (SELECT id FROM outbox WHERE kind = 'cards') ORDER BY id") { Srs.card(it) }

fun Srs.sentCards(sent: Map<Long, Long>) = db.tx {
    for ((id, modified) in sent) db.exec("DELETE FROM outbox WHERE kind = 'cards' AND id = ? AND ? = (SELECT modified FROM cards WHERE id = ?)", arrayOf(id, modified, id))
}

fun Srs.changedSince(rev: Long, upto: Long, limit: Int): List<Pair<Srs.Card, Long>> = db.query(
    "SELECT ${Srs.CARD_COLS.split(", ").joinToString { "c.$it" }}, h.rev FROM hub_rev h JOIN cards c ON c.id = h.card WHERE h.rev > ? AND h.rev <= ? ORDER BY h.rev LIMIT $limit",
    arrayOf(rev, upto)) { Srs.card(it) to it.long(17) }

fun Srs.topRev(): Long = db.query("SELECT IFNULL(MAX(rev), 0) FROM hub_rev") { it.long(0) }.first()

fun Srs.cardsId(): String {
    meta("cards_id")?.let { return it }
    db.exec("INSERT OR IGNORE INTO meta (key, value) VALUES ('cards_id', ?)", arrayOf(java.util.UUID.randomUUID().toString()))
    return meta("cards_id")!!
}

fun Srs.cardByKey(key: String, word: String): Srs.Card? =
    db.query("SELECT ${Srs.CARD_COLS} FROM cards WHERE word = ? ORDER BY (' ' || tags || ' ') LIKE '% ${Srs.DELETED} %', id", arrayOf(word)) { Srs.card(it) }
        .firstOrNull { PeerSync.keyOf(it) == key }

fun Srs.putCard(w: CardWire.Wire, tieWins: Boolean = false): Long? = db.tx {
    val mine = cardByKey(w.key, w.word)
    when {
        mine == null -> {
            var id = w.created
            while (db.query("SELECT 1 FROM cards WHERE id = ?", arrayOf(id)) { 1 }.isNotEmpty()) id++
            db.exec("INSERT INTO cards (id, note, ord, lang, word, sentence, meaning, fields, tags, show, episode, scene, created, modified) VALUES (?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf(id, id, Srs.LANG, w.word, w.sentence, w.meaning, w.fields, w.tags, w.show, w.episode, w.scene, w.created, w.modified))
            id
        }
        w.modified > mine.modified || tieWins && w.modified == mine.modified && CardWire.of(mine)?.copy(created = w.created) != w -> {
            db.exec("UPDATE cards SET word = ?, sentence = ?, meaning = ?, fields = ?, tags = ?, show = ?, episode = ?, scene = ?, modified = ? WHERE id = ?",
                arrayOf(w.word, w.sentence, w.meaning, w.fields, w.tags, w.show, w.episode, w.scene, w.modified, mine.id))
            mine.id
        }
        else -> null
    }
}

fun Srs.topRevlog(): Long = db.query("SELECT IFNULL(MAX(id), 0) FROM revlog") { it.long(0) }.first()

fun Srs.dropVisiting(keep: Set<String>, reviewedUpto: Long): Int = db.tx {
    val gone = db.query("SELECT ${Srs.CARD_COLS} FROM cards c WHERE NOT EXISTS (SELECT 1 FROM outbox o WHERE o.kind = 'cards' AND o.id = c.id) " +
        "AND IFNULL((SELECT MAX(id) FROM revlog r WHERE r.card = c.id), 0) <= CAST(? AS INTEGER)", arrayOf(reviewedUpto)) { Srs.card(it) }
        .filter { PeerSync.keyOf(it) !in keep }
    for (c in gone) db.exec("DELETE FROM cards WHERE id = ?", arrayOf(c.id))
    gone.size
}
