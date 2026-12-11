package kumahub.srs

import org.json.JSONArray
import org.json.JSONObject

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

fun Srs.putCard(w: CardWire.Wire, tieWins: Boolean = false, relay: Boolean = false): Long? = db.tx {
    val mine = cardByKey(w.key, w.word)
    val id = when {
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
    if (id != null && relay) db.exec("INSERT OR IGNORE INTO outbox (kind, id) VALUES ('cards', ?)", arrayOf(id))
    id
}

fun Srs.history(cardId: Long): JSONArray = JSONArray(db.query("SELECT id, time, rating, device FROM revlog WHERE card = ? ORDER BY id", arrayOf(cardId)) {
    JSONObject().put("id", it.long(0)).put("time", it.long(1)).put("ease", it.int(2)).put("device", it.string(3))
})

fun Srs.dropVisiting(keep: Set<String>, me: String, builtAt: Long): Int = db.tx {
    val gone = db.query("SELECT ${Srs.CARD_COLS} FROM cards c WHERE NOT EXISTS (SELECT 1 FROM outbox o WHERE o.kind = 'cards' AND o.id = c.id) " +
        "AND NOT EXISTS (SELECT 1 FROM revlog r WHERE r.card = c.id AND r.device = ? AND r.time >= CAST(? AS INTEGER))", arrayOf(me, builtAt)) { Srs.card(it) }
        .filter { PeerSync.keyOf(it) !in keep }
    for (c in gone) db.exec("DELETE FROM cards WHERE id = ?", arrayOf(c.id))
    gone.size
}
