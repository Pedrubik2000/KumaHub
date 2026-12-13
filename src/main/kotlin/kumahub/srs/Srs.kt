package kumahub.srs

import kumahub.srs.Fsrs6

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.random.Random

class Srs(val db: SqlDb, private val device: String) {
    init {
        if (db.query("PRAGMA user_version") { it.int(0) }.first() < 1) db.tx { SCHEMA.forEach { db.exec(it) }; db.exec("PRAGMA user_version = 1") }
        LOCAL.forEach { db.exec(it) }
    }

    data class Card(
        val id: Long, val note: Long, val ord: Int, val word: String, val sentence: String, val meaning: String,
        val fields: String, val tags: String, val show: String?, val episode: String?, val scene: Int?,
        val created: Long, val modified: Long, val stability: Double?, val difficulty: Double?, val lastReview: Long?, val due: Long?,
    )

    data class CardContext(val id: Long, val card: Long, val time: Long, val title: String?, val volume: String?,
                           val page: Int?, val sentence: String?, val image: String?)

    data class Watch(val episode: String? = null, val scene: Int? = null, val subs: String? = null,
                     val lookedUp: Boolean? = null, val speed: Double? = null, val heard: Int? = null)

    val fsrs: Fsrs6 get() = scheduler ?: run {
        val w = meta("params")?.let { JSONArray(it) }?.let { a -> DoubleArray(a.length()) { a.getDouble(it) } } ?: Fsrs6.DEFAULT
        val r = meta("retention")?.let { JSONObject(it).optDouble(LANG, 0.9) } ?: 0.9
        Fsrs6(w, r).also { scheduler = it }
    }
    @Volatile private var scheduler: Fsrs6? = null

    fun meta(key: String): String? = db.query("SELECT value FROM meta WHERE key = ?", arrayOf(key)) { it.string(0) }.firstOrNull()

    fun cards(notes: Collection<Long>? = null): List<Card> = if (notes?.isEmpty() == true) emptyList() else
        db.query("SELECT $CARD_COLS FROM cards WHERE (' ' || tags || ' ') NOT LIKE '% $DELETED %'" + notes?.let { " AND note IN (${it.joinToString(",")})" }.orEmpty()) { card(it) }

    fun cardId(word: String): Long? =
        db.query("SELECT id FROM cards WHERE word = ? AND (' ' || tags || ' ') NOT LIKE '% $DELETED %' ORDER BY id LIMIT 1", arrayOf(word)) { it.long(0) }.firstOrNull()

    fun dueCount(time: Long, withMedia: Boolean = false, reviewedOnly: Boolean = false): Int = db.query(
        "SELECT COUNT(*) FROM cards WHERE (due IS NULL OR due <= CAST(? AS INTEGER)) AND (' ' || tags || ' ') NOT LIKE '% $DELETED %'" +
            (if (reviewedOnly) " AND due IS NOT NULL" else "") +
            if (withMedia) " AND fields LIKE '%[audio:%' AND fields LIKE '%<img%'" else "", arrayOf("$time")) { it.int(0) }.first()

    fun dueCounts(time: Long, withMedia: Boolean = false): DueCounts = db.query(
        "SELECT COUNT(*), IFNULL(SUM(due IS NOT NULL), 0) FROM cards WHERE (due IS NULL OR due <= CAST(? AS INTEGER)) AND (' ' || tags || ' ') NOT LIKE '% $DELETED %'" +
            if (withMedia) " AND fields LIKE '%[audio:%' AND fields LIKE '%<img%'" else "", arrayOf("$time")) { DueCounts(it.int(0), it.int(1)) }.first()

    @Volatile var onRated: (() -> Unit)? = null

    fun reloadFsrs() { scheduler = null }

    fun cardsById(ids: Collection<Long>): List<Card> = ids.chunked(500).flatMap { part ->
        db.query("SELECT $CARD_COLS FROM cards WHERE (' ' || tags || ' ') NOT LIKE '% $DELETED %' AND id IN (${part.joinToString(",")})") { card(it) }
    }

    fun stamps(): List<Triple<Long, Long, Long?>> =
        db.query("SELECT id, modified, due FROM cards WHERE (' ' || tags || ' ') NOT LIKE '% $DELETED %'") { Triple(it.long(0), it.long(1), if (it.isNull(2)) null else it.long(2)) }

    fun cardsWith(ch: String, entity: String = ch): List<Card> =
        db.query("SELECT $CARD_COLS FROM cards WHERE (' ' || tags || ' ') NOT LIKE '% $DELETED %' AND (instr(word, ?) > 0 OR instr(word, ?) > 0) ORDER BY id", arrayOf(ch, entity)) { card(it) }

    val mineLock = Any()

    @Volatile var timing: ((String) -> Unit)? = null
    private inline fun <T> timed(what: String, block: () -> T): T {
        val t = System.nanoTime()
        try { return block() } finally { timing?.invoke("$what timing ${(System.nanoTime() - t) / 1_000_000} ms") }
    }

    fun due(now: Long): List<Card> = db.query(
        "SELECT $CARD_COLS FROM cards WHERE (' ' || tags || ' ') NOT LIKE '% $DELETED %' AND (due IS NULL OR due <= ?) ORDER BY due IS NULL, COALESCE(due, created), id",
        arrayOf("$now")) { card(it) }

    fun card(id: Long): Card? = db.query("SELECT $CARD_COLS FROM cards WHERE id = ?", arrayOf("$id")) { card(it) }.firstOrNull()

    fun addCard(word: String, sentence: String, meaning: String, show: String?, episode: String?, scene: Int?,
                fields: String = "{}", tags: String = "", now: Long = System.currentTimeMillis()): Card {
        var id = now
        while (true) {
            val v = mapOf(
                "id" to id, "note" to id, "ord" to 0, "lang" to LANG, "word" to word, "sentence" to sentence,
                "meaning" to meaning, "fields" to fields, "tags" to tags, "show" to show, "episode" to episode,
                "scene" to scene, "created" to now, "modified" to now,
            )
            try { append("cards", v); return card(id)!! } catch (_: SqlConstraintException) { id++ }
        }
    }

    fun rate(cardId: Long, rating: Int, watch: Watch = Watch(), answerMs: Long? = null, now: Long = System.currentTimeMillis(), revlogId: Long = newId(now)): Fsrs6.State = timed("rate") {
        require(rating in 1..4)
        val c = requireNotNull(card(cardId)) { "no card $cardId" }
        val before = c.stability?.let { Fsrs6.State(it, c.difficulty!!) }
        val days = c.lastReview?.let { elapsedDays(it, now) } ?: 0
        val r = before?.let { fsrs.retrievability(days.toDouble(), it.stability) }
        val after = fsrs.next(before, days, rating)
        val heard = watch.heard ?: db.query("SELECT COUNT(*) FROM exposures WHERE card = ? AND time > ?",
            arrayOf("$cardId", "${c.lastReview ?: c.created}")) { it.int(0) }.firstOrNull() ?: 0
        db.tx {
            append("revlog", mapOf(
                "id" to revlogId, "card" to cardId, "time" to now, "rating" to rating, "answer_ms" to answerMs,
                "device" to device, "s_before" to before?.stability, "d_before" to before?.difficulty,
                "s_after" to after.stability, "d_after" to after.difficulty, "r" to r,
                "episode" to watch.episode, "scene" to watch.scene, "subs" to watch.subs,
                "looked_up" to watch.lookedUp?.let { if (it) 1 else 0 }, "speed" to watch.speed, "heard" to heard,
            ))
            cache(cardId, after, now)
        }
        runCatching { onRated?.invoke() }
        after
    }

    fun undo(cardId: Long, now: Long = System.currentTimeMillis()): Fsrs6.State? = timed("undo") {
        val c = requireNotNull(card(cardId)) { "no card $cardId" }
        val rows = history(cardId)
        if (replay(rows, fsrs) == null) return@timed null
        val back = replay(rows + (now to 0), fsrs)
        db.tx {
            append("revlog", mapOf(
                "id" to newId(now), "card" to cardId, "time" to now, "rating" to 0, "device" to device,
                "s_before" to c.stability, "d_before" to c.difficulty,
                "s_after" to back?.state?.stability, "d_after" to back?.state?.difficulty,
            ))
            if (back == null) cache(cardId, null, null) else cache(cardId, back.state, back.lastReview)
        }
        runCatching { onRated?.invoke() }
        back?.state
    }

    fun expose(cardId: Long, episode: String?, scene: Int?, subs: String?, now: Long = System.currentTimeMillis()) {
        append("exposures", mapOf("id" to newId(now), "card" to cardId, "time" to now, "episode" to episode, "scene" to scene, "subs" to subs))
    }

    fun addContext(card: Long, title: String?, volume: String?, page: Int?, sentence: String?, image: String?, now: Long = System.currentTimeMillis()): Long =
        db.tx {
            db.query("SELECT id FROM contexts WHERE card = ? AND IFNULL(title, '') = ? AND IFNULL(volume, '') = ? AND IFNULL(page, -1) = CAST(? AS INTEGER) AND IFNULL(sentence, '') = ?", arrayOf<Any?>("$card", title ?: "", volume ?: "", "${page ?: -1}", sentence ?: "")) { it.long(0) }.firstOrNull()
                ?: run {
                    insert("contexts", mapOf("card" to card, "time" to now, "title" to title, "volume" to volume, "page" to page, "sentence" to sentence, "image" to image)); touchCard(card)
                    db.query("SELECT last_insert_rowid()") { it.long(0) }.first()
                }
        }

    fun contexts(card: Long): List<CardContext> = db.query("SELECT id, card, time, title, volume, page, sentence, image FROM contexts WHERE card = ? ORDER BY time DESC, id DESC", arrayOf("$card"))
        { c -> CardContext(c.long(0), c.long(1), c.long(2), c.stringOrNull(3), c.stringOrNull(4), if (c.isNull(5)) null else c.int(5), c.stringOrNull(6), c.stringOrNull(7)) }

    fun updateCard(id: Long, word: String, sentence: String, meaning: String, fields: String, tags: String, now: Long = System.currentTimeMillis()) {
        db.tx {
            db.exec("UPDATE cards SET word = ?, sentence = ?, meaning = ?, fields = ?, tags = ?, modified = ? WHERE id = ?",
                arrayOf(word, sentence, meaning, fields, tags, now, id))
            insert("outbox", mapOf("kind" to "cards", "id" to id), "OR IGNORE")
        }
    }


    fun counts(only: Collection<Long>? = null): Map<Long, Pair<Int, Int>> = HashMap<Long, Pair<Int, Int>>().apply {
        if (only != null && only.isEmpty()) return@apply
        db.query("SELECT card, SUM(CASE WHEN rating > 0 THEN 1 ELSE -1 END), SUM(rating = 1) FROM revlog" + only?.let { " WHERE card IN (${it.joinToString(",")})" }.orEmpty() + " GROUP BY card") { c -> put(c.long(0), c.int(1) to c.int(2)) }
    }

    fun replayAll(only: Set<Long>? = null) {
        db.tx {
            val rows = HashMap<Long, MutableList<Pair<Long, Int>>>()
            db.query("SELECT card, time, rating FROM revlog ORDER BY time, id") { c ->
                if (only == null || c.long(0) in only) rows.getOrPut(c.long(0)) { mutableListOf() }.add(c.long(1) to c.int(2))
                Unit
            }
            for ((id, r) in rows) replay(r, fsrs).let { cache(id, it?.state, it?.lastReview) }
        }
    }

    fun revlogIds(): Set<Long> = db.query("SELECT id FROM revlog") { it.long(0) }.toSet()

    fun take(events: List<Pair<JSONObject, Long>>) {
        db.tx {
            for ((e, card) in events) insert("revlog", mapOf(
                "id" to e.getLong("id"), "card" to card, "time" to e.getLong("time"), "rating" to e.getInt("ease"), "device" to e.optString("device"),
            ), "OR IGNORE")
        }
        replayAll(events.map { it.second }.toSet())
    }

    fun useFsrs(params: String?, retention: String?) {
        if (meta("params") == params && meta("retention") == retention) return
        for ((k, v) in listOf("params" to params, "retention" to retention))
            if (v == null) db.exec("DELETE FROM meta WHERE key = ?", arrayOf(k)) else insert("meta", mapOf("key" to k, "value" to v), "OR REPLACE")
        scheduler = null
        replayAll()
    }

    fun replaceKnown(entries: Set<String>) = db.tx { replaceTable(KnownRule.KNOWN_WORDS, entries) }

    fun replaceMarked(words: Set<String>) = db.tx { replaceTable("marked_words", words, "word") }

    fun setMarked(word: String, known: Boolean) {
        if (known) db.exec("INSERT OR IGNORE INTO marked_words (word) VALUES (?)", arrayOf(word)) else db.exec("DELETE FROM marked_words WHERE word = ?", arrayOf(word))
    }

    fun mark(word: String, known: Boolean, nowSecs: Long = System.currentTimeMillis() / 1000) = db.tx {
        db.exec("INSERT OR REPLACE INTO my_marks (word, known, time) VALUES (?, ?, ?)", arrayOf(word, if (known) 1 else 0, nowSecs))
        setMarked(word, known)
    }

    fun myMarks(): Map<String, Pair<Boolean, Long>> =
        db.query("SELECT word, known, time FROM my_marks") { Triple(it.string(0), it.int(1) == 1, it.long(2)) }.associate { it.first to (it.second to it.third) }

    fun markedWords(): Set<String> = db.query("SELECT word FROM marked_words") { it.string(0) }.toSet()

    fun isKnownSpelling(word: String): Boolean = known(word, word)

    fun knownKeys(): Set<String> = db.query(KnownRule.ALL) { it.string(0) }.toSet()

    fun isKnown(word: String, reading: String): Boolean = known(word, WordKey.japaneseKey(word, reading))

    private fun known(a: String, b: String): Boolean = known(a) || (b != a && known(b))

    private fun known(e: String): Boolean = db.query(KnownRule.ONE, Array(KnownRule.ARGS) { e }) { it.int(0) }.first() == 1

    fun replaceAnki(words: Set<String>, time: Long) = db.tx {
        replaceTable(KnownRule.ANKI_WORDS, words)
        insert("meta", mapOf("key" to ANKI_TIME, "value" to "$time"), "OR REPLACE")
    }

    fun ankiCount(): Int = count(KnownRule.ANKI_WORDS)

    fun ankiTime(): Long = meta(ANKI_TIME)?.toLongOrNull() ?: 0

    fun jitenImport(): JitenState {
        val choice = (meta("jiten_choice") ?: "").split('|', limit = 2)
        return JitenState(
            meta("jiten_time")?.toLongOrNull() ?: 0, choice[0].toIntOrNull() ?: 0,
            choice.getOrElse(1) { "" }.split(',').filter { it.isNotBlank() }, count(KnownRule.JITEN_WORDS),
        )
    }

    fun replaceJiten(imp: KnownImport, top: Int, sets: List<String>) = db.tx {
        val old = column(KnownRule.JITEN_WORDS, "entry")
        val cand = ((column("jiten_added", "entry") + column("jiten_pending", "entry")) intersect old) - imp.words - mined()
        if (cand.isNotEmpty()) replaceTable(KnownRule.KNOWN_WORDS, column(KnownRule.KNOWN_WORDS, "entry") - cand)
        replaceTable("delta_add", imp.words)
        replaceTable("delta_remove", (column("delta_remove", "entry") - imp.words) + cand)
        replaceTable(KnownRule.JITEN_WORDS, imp.words)
        if (imp.words.isEmpty()) for (k in listOf("jiten_time", "jiten_choice")) db.exec("DELETE FROM meta WHERE key = ?", arrayOf(k))
        else {
            insert("meta", mapOf("key" to "jiten_time", "value" to "${imp.time}"), "OR REPLACE")
            insert("meta", mapOf("key" to "jiten_choice", "value" to "$top|${sets.joinToString(",")}"), "OR REPLACE")
        }
    }

    private fun mined(): Set<String> =
        cards().mapNotNull { PeerSync.keyOf(it)?.removePrefix("ja|")?.substringBefore('\t') }.toSet() +
            column(KnownRule.KNOWN_WORDS, "entry").filter { '\t' in it }.map { it.substringBefore('\t') } +
            cardedWords().map { it.substringBefore('\t') }

    fun takeCarded(carded: JSONObject, own: String) = db.tx {
        db.exec("DELETE FROM carded_devices")
        for (d in carded.keys()) {
            val t = carded.optJSONObject(d) ?: continue
            if (d != own) db.exec("INSERT INTO carded_devices (device, made, body) VALUES (?, ?, ?)", arrayOf(d, t.optLong("made"), t.toString()))
        }
    }

    fun carded(): List<Pair<String, List<String>>> = db.query("SELECT body FROM carded_devices") { it.string(0) }.flatMap { b ->
        val o = JSONObject(b)
        val f = o.optJSONObject("forms")
        val keys = o.optJSONArray("keys") ?: return@flatMap emptyList()
        List(keys.length()) { keys.getString(it) }.filter { it.startsWith("ja|") }.map { k ->
            k.removePrefix("ja|") to (f?.optJSONArray(k)?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty())
        }
    }

    private fun cardedWords(): Set<String> = carded().flatMapTo(HashSet()) { (k, f) -> listOf(k) + f }

    fun listedWords(): Set<String> = column(KnownRule.KNOWN_WORDS, "entry")

    private fun column(table: String, col: String): Set<String> = db.query("SELECT $col FROM $table") { it.string(0) }.toSet()

    private fun replaceTable(table: String, values: Set<String>, col: String = "entry") {
        val old = column(table, col)
        for (v in old - values) db.exec("DELETE FROM $table WHERE $col = ?", arrayOf(v))
        for (v in values - old) db.exec("INSERT OR IGNORE INTO $table ($col) VALUES (?)", arrayOf(v))
    }

    fun sharedWords(): Set<String> = column(KnownRule.SHARED_WORDS, "entry")

    fun sharedTime(): String? = meta(SHARED_TIME)

    fun pendingShared(): Pair<Long, List<String>>? =
        if (meta(SHARED_PENDING) == "1") (meta(SHARED_TIME)?.toLongOrNull() ?: 0) to sharedWords().sorted() else null

    fun forgetShared() = db.tx {
        db.exec("DELETE FROM meta WHERE key IN (?, ?, ?)", arrayOf(SHARED_TIME, SHARED_PENDING, SHARED_TAKEN))
        db.exec("DELETE FROM shared_words")
        db.exec("DELETE FROM carded_devices")
        db.exec("DELETE FROM jiten_pending")
    }

    fun takeShared(time: Long, words: Set<String>?) = db.tx {
        if (words == null) return@tx
        insert("meta", mapOf("key" to SHARED_TAKEN, "value" to "1"), "OR REPLACE")
        val mine = meta(SHARED_TIME)?.toLongOrNull() ?: 0
        val pending = meta(SHARED_PENDING) == "1"
        if (time < mine && pending) return@tx
        if (time > mine) {
            replaceTable(KnownRule.SHARED_WORDS, words)
            insert("meta", mapOf("key" to SHARED_TIME, "value" to "$time"), "OR REPLACE")
        }
        if (time >= mine) db.exec("DELETE FROM meta WHERE key = ?", arrayOf(SHARED_PENDING))
        if (pending && time == mine) replaceTable("jiten_added", (column("jiten_added", "entry") + column("jiten_pending", "entry")) intersect column(KnownRule.JITEN_WORDS, "entry"))
        if (pending) db.exec("DELETE FROM jiten_pending")
        val add = column("delta_add", "entry"); val remove = column("delta_remove", "entry")
        if (add.isEmpty() && remove.isEmpty()) return@tx
        val hub = sharedWords()
        val result = (hub + add) - (remove - mined())
        if (result == hub) { db.exec("DELETE FROM delta_add"); db.exec("DELETE FROM delta_remove"); return@tx }
        replaceTable("jiten_pending", add - hub)
        replaceTable(KnownRule.SHARED_WORDS, result)
        insert("meta", mapOf("key" to SHARED_TIME, "value" to "${maxOf(System.currentTimeMillis(), (meta(SHARED_TIME)?.toLongOrNull() ?: 0) + 1)}"), "OR REPLACE")
        insert("meta", mapOf("key" to SHARED_PENDING, "value" to "1"), "OR REPLACE")
    }

    fun knownLayers(): KnownLayers {
        val (k, j, m, a) = KnownRule.layers(db.query(KnownRule.UNKNOWN) { it.string(0) }.toSet(), ::column)
        return KnownLayers(k.size, j.size, m.size, k.size + j.size + m.size + a.size, a.size)
    }

    private fun count(table: String) = db.query("SELECT COUNT(*) FROM $table") { it.int(0) }.first()

    private fun insert(table: String, v: Map<String, Any?>, or: String = "") =
        db.exec("INSERT $or INTO $table (${v.keys.joinToString()}) VALUES (${v.keys.joinToString { "?" }})", v.values.toTypedArray())

    private fun append(table: String, v: Map<String, Any?>) = db.tx { insert(table, v); if (table == "cards") insert("outbox", mapOf("kind" to table, "id" to v["id"]), "OR IGNORE") }

    fun dump(): JSONObject = JSONObject().apply {
        for (t in listOf("meta", "cards", "revlog", "exposures"))
            put(t, JSONArray(db.query("SELECT * FROM $t" + if (t == "meta") " WHERE key NOT LIKE 'jiten!_%' ESCAPE '!' AND key <> '$ANKI_TIME'" else "") { json(it) }))
    }

    private fun json(c: SqlRow) = JSONObject().apply {
        for (i in 0 until c.columnCount) put(c.name(i), c.value(i) ?: JSONObject.NULL)
    }

    fun lastRevlogId(cardId: Long): Long? = db.query("SELECT id FROM revlog WHERE card = ? ORDER BY time DESC, id DESC LIMIT 1", arrayOf("$cardId")) { it.long(0) }.firstOrNull()

    private fun history(cardId: Long) = db.query("SELECT time, rating FROM revlog WHERE card = ? ORDER BY time, id", arrayOf("$cardId")) { c -> c.long(0) to c.int(1) }

    private fun cache(cardId: Long, s: Fsrs6.State?, lastReview: Long?) {
        db.exec("UPDATE cards SET stability = ?, difficulty = ?, last_review = ?, due = ? WHERE id = ?", arrayOf(
            s?.stability, s?.difficulty, lastReview,
            if (s == null || lastReview == null) null else lastReview + fsrs.interval(s.stability) * DAY, cardId))
    }

    data class Replayed(val state: Fsrs6.State, val lastReview: Long)

    companion object {
        const val DAY = 86_400_000L

        private const val SHARED_TIME = "jiten_shared_time"
        private const val SHARED_TAKEN = "jiten_shared_taken"
        private const val SHARED_PENDING = "jiten_shared_pending"
        private const val ANKI_TIME = "anki_time"

        const val LANG = "ja"

        fun newId(timeMs: Long = System.currentTimeMillis()) = timeMs * 1000 + Random.nextInt(1000)

        fun elapsedDays(from: Long, to: Long) = Math.floorDiv(to - from, DAY).toInt().coerceAtLeast(0)

        fun replay(rows: List<Pair<Long, Int>>, fsrs: Fsrs6): Replayed? {
            val standing = ArrayList<Pair<Long, Int>>()
            for (r in rows) if (r.second == 0) standing.removeLastOrNull() else standing.add(r)
            var out: Replayed? = null
            for ((t, rating) in standing) {
                val days = out?.let { elapsedDays(it.lastReview, t) } ?: 0
                out = Replayed(fsrs.next(out?.state, days, rating), t)
            }
            return out
        }

        fun nextDay(now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Long {
            val t = Instant.ofEpochMilli(now).atZone(zone)
            val four = t.toLocalDate().atTime(LocalTime.of(4, 0)).atZone(zone)
            return (if (t.isBefore(four)) four else four.plusDays(1)).toInstant().toEpochMilli()
        }

        fun state(due: Long?, now: Long = System.currentTimeMillis()): String = when {
            due == null -> "b"
            due < nextDay(now) -> "d"
            else -> "k"
        }

        const val DELETED = "kumapie::deleted"
        internal const val CARD_COLS = "id, note, ord, word, sentence, meaning, fields, tags, show, episode, scene, created, modified, stability, difficulty, last_review, due"

        internal fun card(c: SqlRow) = Card(
            c.long(0), c.long(1), c.int(2), c.string(3), c.string(4), c.string(5), c.string(6), c.string(7),
            c.stringOrNull(8), c.stringOrNull(9), if (c.isNull(10)) null else c.int(10), c.long(11), c.long(12),
            if (c.isNull(13)) null else c.double(13), if (c.isNull(14)) null else c.double(14),
            if (c.isNull(15)) null else c.long(15), if (c.isNull(16)) null else c.long(16),
        )

        private fun SqlRow.stringOrNull(i: Int) = if (isNull(i)) null else string(i)

        val LOCAL = listOf(
            """CREATE TABLE IF NOT EXISTS contexts (
                id INTEGER PRIMARY KEY, card INTEGER NOT NULL, time INTEGER NOT NULL,
                title TEXT, volume TEXT, page INTEGER, sentence TEXT, image TEXT)""",
            "CREATE INDEX IF NOT EXISTS contexts_card ON contexts(card)",
            "CREATE INDEX IF NOT EXISTS cards_due ON cards(due)",
            "CREATE TABLE IF NOT EXISTS known_words (entry TEXT PRIMARY KEY)",
            "CREATE TABLE IF NOT EXISTS marked_words (word TEXT PRIMARY KEY)",
            "CREATE TABLE IF NOT EXISTS jiten_words (entry TEXT PRIMARY KEY)",
            "CREATE TABLE IF NOT EXISTS anki_words (entry TEXT PRIMARY KEY)",
            "CREATE TABLE IF NOT EXISTS shared_words (entry TEXT PRIMARY KEY)",
            "CREATE TABLE IF NOT EXISTS delta_add (entry TEXT PRIMARY KEY)",
            "CREATE TABLE IF NOT EXISTS delta_remove (entry TEXT PRIMARY KEY)",
            "CREATE TABLE IF NOT EXISTS jiten_added (entry TEXT PRIMARY KEY)",
            "CREATE TABLE IF NOT EXISTS jiten_pending (entry TEXT PRIMARY KEY)",
            "CREATE TABLE IF NOT EXISTS carded_devices (device TEXT PRIMARY KEY, made INTEGER NOT NULL, body TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS my_marks (word TEXT PRIMARY KEY, known INTEGER NOT NULL, time INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS hub_rev (card INTEGER PRIMARY KEY, rev INTEGER NOT NULL)",
            "CREATE INDEX IF NOT EXISTS hub_rev_rev ON hub_rev(rev)",
            "CREATE TRIGGER IF NOT EXISTS hub_rev_ins AFTER INSERT ON cards BEGIN INSERT OR REPLACE INTO hub_rev (card, rev) VALUES (new.id, (SELECT IFNULL(MAX(rev), 0) + 1 FROM hub_rev)); END",
            "CREATE TRIGGER IF NOT EXISTS hub_rev_upd AFTER UPDATE OF word, sentence, meaning, fields, tags, modified ON cards BEGIN INSERT OR REPLACE INTO hub_rev (card, rev) VALUES (new.id, (SELECT IFNULL(MAX(rev), 0) + 1 FROM hub_rev)); END",
            "INSERT OR IGNORE INTO hub_rev (card, rev) SELECT id, 1 FROM cards",
            "CREATE TABLE IF NOT EXISTS card_rank (card INTEGER PRIMARY KEY, rank INTEGER NOT NULL)",
            "CREATE TRIGGER IF NOT EXISTS card_rank_gone AFTER DELETE ON cards BEGIN DELETE FROM card_rank WHERE card = old.id; END",
            "DELETE FROM card_rank WHERE card NOT IN (SELECT id FROM cards)",
            "CREATE TABLE IF NOT EXISTS hub_held (hub TEXT NOT NULL, key TEXT NOT NULL, PRIMARY KEY (hub, key))",
            "DELETE FROM outbox WHERE kind IN ('revlog', 'exposures')",
        )

        val SCHEMA = listOf(
            "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
            """CREATE TABLE cards (
                id INTEGER PRIMARY KEY, note INTEGER NOT NULL, ord INTEGER NOT NULL DEFAULT 0, lang TEXT NOT NULL,
                word TEXT NOT NULL, sentence TEXT NOT NULL DEFAULT '', meaning TEXT NOT NULL DEFAULT '',
                fields TEXT NOT NULL DEFAULT '{}', tags TEXT NOT NULL DEFAULT '', show TEXT, episode TEXT, scene INTEGER,
                created INTEGER NOT NULL, modified INTEGER NOT NULL,
                stability REAL, difficulty REAL, last_review INTEGER, due INTEGER)""",
            "CREATE UNIQUE INDEX cards_note_ord ON cards(note, ord)",
            "CREATE INDEX cards_word ON cards(word)",
            """CREATE TABLE revlog (
                id INTEGER PRIMARY KEY, card INTEGER NOT NULL, time INTEGER NOT NULL, rating INTEGER NOT NULL,
                answer_ms INTEGER, device TEXT NOT NULL,
                s_before REAL, d_before REAL, s_after REAL, d_after REAL, r REAL,
                episode TEXT, scene INTEGER, subs TEXT, looked_up INTEGER, speed REAL, heard INTEGER)""",
            "CREATE INDEX revlog_card ON revlog(card, time)",
            """CREATE TABLE exposures (
                id INTEGER PRIMARY KEY, card INTEGER NOT NULL, time INTEGER NOT NULL,
                episode TEXT, scene INTEGER, subs TEXT)""",
            "CREATE INDEX exposures_card ON exposures(card, time)",
            "CREATE TABLE outbox (kind TEXT NOT NULL, id INTEGER NOT NULL, PRIMARY KEY (kind, id))",
        ) + listOf("revlog", "exposures").flatMap { t ->
            listOf("UPDATE", "DELETE").map { op ->
                "CREATE TRIGGER ${t}_no_${op.lowercase()} BEFORE $op ON $t BEGIN SELECT RAISE(ABORT, '$t is append-only'); END"
            }
        }
    }
}

data class JitenState(val time: Long, val top: Int, val sets: List<String>, val count: Int)

data class KnownLayers(val kumapie: Int, val jiten: Int, val marks: Int, val total: Int, val anki: Int = 0)

data class DueCounts(val all: Int, val reviewed: Int)
