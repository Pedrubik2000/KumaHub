package kumahub.srs

import org.json.JSONArray
import org.json.JSONObject

fun Srs.outboxCards(): List<Srs.Card> =
    db.query("SELECT ${Srs.CARD_COLS} FROM cards WHERE id IN (SELECT id FROM outbox WHERE kind = 'cards') ORDER BY id") { Srs.card(it) }

fun Srs.sentCards(sent: Map<Long, Long>) = db.tx {
    for ((id, rev) in sent) db.exec("DELETE FROM outbox WHERE kind = 'cards' AND id = ? AND CAST(? AS INTEGER) = (SELECT rev FROM hub_rev WHERE card = ?)", arrayOf(id, rev, id))
}

fun Srs.outboxRevs(): Map<Long, Long> =
    db.query("SELECT card, rev FROM hub_rev WHERE card IN (SELECT id FROM outbox WHERE kind = 'cards')") { it.long(0) to it.long(1) }.toMap()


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

fun Srs.held(hub: String, keys: Collection<String>) = db.tx {
    db.exec("DELETE FROM hub_held WHERE hub <> ?", arrayOf(hub))
    for (k in keys) db.exec("INSERT OR IGNORE INTO hub_held (hub, key) VALUES (?, ?)", arrayOf(hub, k))
}

fun Srs.dropVisiting(keep: Set<String>, builtAt: Long, hub: String): Int = db.tx {
    val done = db.query("SELECT ${Srs.CARD_COLS} FROM cards c WHERE NOT EXISTS (SELECT 1 FROM outbox o WHERE o.kind = 'cards' AND o.id = c.id) " +
        "AND NOT EXISTS (SELECT 1 FROM revlog r WHERE r.card = c.id AND r.time >= CAST(? AS INTEGER))", arrayOf(builtAt)) { Srs.card(it) }
        .mapNotNull { c -> PeerSync.keyOf(c)?.takeIf { it !in keep }?.let { c to it } }
    val held = db.query("SELECT key FROM hub_held WHERE hub = ?", arrayOf(hub)) { it.string(0) }.toSet()
    val (gone, unsure) = done.partition { it.second in held }
    for ((c, k) in gone) {
        db.exec("DELETE FROM cards WHERE id = ?", arrayOf(c.id))
        db.exec("DELETE FROM hub_held WHERE hub = ? AND key = ?", arrayOf(hub, k))
    }
    for ((c, _) in unsure) db.exec("INSERT OR IGNORE INTO outbox (kind, id) VALUES ('cards', ?)", arrayOf(c.id))
    gone.size
}

fun Srs.touchCard(id: Long, outbox: Boolean = true) {
    db.exec("INSERT OR REPLACE INTO hub_rev (card, rev) VALUES (?, (SELECT IFNULL(MAX(rev), 0) + 1 FROM hub_rev))", arrayOf(id))
    if (outbox) db.exec("INSERT OR IGNORE INTO outbox (kind, id) VALUES ('cards', ?)", arrayOf(id))
}

fun Srs.wire(c: Srs.Card): JSONObject? = CardWire.of(c)?.let { w ->
    CardWire.json(w).put("contexts", JSONArray(contexts(c.id).map { x ->
        JSONObject().put("time", x.time).put("title", x.title ?: JSONObject.NULL).put("volume", x.volume ?: JSONObject.NULL)
            .put("page", x.page ?: JSONObject.NULL).put("sentence", x.sentence ?: JSONObject.NULL)
            .put("image", x.image?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf(CardWire::safe) ?: JSONObject.NULL)
    }))
}

fun Srs.mergeContexts(id: Long, a: JSONArray?, mediaDir: java.io.File?): Int {
    if (a == null || a.length() == 0) return 0
    var added = 0
    val have = contexts(id).map { listOf(it.time, it.title, it.volume, it.page, it.sentence) }.toSet()
    for (i in 0 until a.length()) {
        val x = a.optJSONObject(i) ?: continue
        fun s(k: String) = if (x.isNull(k)) null else x.optString(k)
        val page = if (x.isNull("page")) null else x.optInt("page")
        if (listOf(x.optLong("time"), s("title"), s("volume"), page, s("sentence")) in have) continue
        db.exec("INSERT INTO contexts (card, time, title, volume, page, sentence, image) VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf(id, x.optLong("time"), s("title"), s("volume"), page, s("sentence"), s("image")?.takeIf(CardWire::safe)?.let { n -> mediaDir?.let { java.io.File(it, n).path } ?: n }))
        added++
    }
    return added
}

