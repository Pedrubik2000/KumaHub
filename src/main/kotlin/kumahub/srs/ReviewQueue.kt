package kumahub.srs

import org.json.JSONObject

data class ReviewLimits(
    val newPerDay: Int = 20,
    val maxPerDay: Int = 200,
    val byFrequency: Boolean = true,
    val buryWord: Boolean = true,
    val leechAt: Int = 8,
    val markLeeches: Boolean = false,
) {
    companion object {
        const val NEW = "shared.review.new_per_day"
        const val MAX = "shared.review.max_per_day"
        const val ORDER = "shared.review.new_order"
        const val LEECH = "leech"
        const val SUSPENDED = "suspended"

        fun from(setting: (String) -> String?): ReviewLimits = ReviewLimits(
            newPerDay = setting(NEW)?.toIntOrNull()?.coerceAtLeast(0) ?: 20,
            maxPerDay = setting(MAX)?.toIntOrNull()?.coerceAtLeast(0) ?: 200,
            byFrequency = setting(ORDER) != "mined",
        )
    }
}

data class DayCounts(val newDone: Int, val reviewsDone: Int, val newLeft: Int, val reviewsLeft: Int)

private const val LIVE = "(' ' || c.tags || ' ') NOT LIKE '% ${Srs.DELETED} %' AND (' ' || c.tags || ' ') NOT LIKE '% ${ReviewLimits.SUSPENDED} %'"

fun Srs.dayCounts(now: Long, limits: ReviewLimits): DayCounts {
    val start = Srs.nextDay(now) - Srs.DAY
    val (newDone, reviewsDone) = db.query(
        "SELECT IFNULL(SUM(first >= CAST(? AS INTEGER)), 0), IFNULL(SUM(first < CAST(? AS INTEGER)), 0) FROM (SELECT MIN(time) AS first FROM revlog WHERE rating > 0 " +
            "AND card IN (SELECT card FROM revlog WHERE time >= CAST(? AS INTEGER) AND rating > 0) GROUP BY card)",
        arrayOf(start, start, start)) { it.int(0) to it.int(1) }.first()
    return DayCounts(newDone, reviewsDone, (limits.newPerDay - newDone).coerceAtLeast(0), (limits.maxPerDay - reviewsDone).coerceAtLeast(0))
}

fun Srs.markLeeches(leechAt: Int, now: Long = System.currentTimeMillis()): Int {
    val leeches = db.query(
        "SELECT r.card FROM revlog r JOIN cards c ON c.id = r.card WHERE r.rating = 1 AND r.time > (SELECT MIN(time) FROM revlog f WHERE f.card = r.card AND f.rating > 0) AND $LIVE " +
            "AND (' ' || c.tags || ' ') NOT LIKE '% ${ReviewLimits.LEECH} %' GROUP BY r.card HAVING COUNT(*) >= CAST(? AS INTEGER)", arrayOf(leechAt)) { it.long(0) }
    for (c in cardsById(leeches)) updateCard(c.id, c.word, c.sentence, c.meaning, c.fields, "${c.tags} ${ReviewLimits.LEECH} ${ReviewLimits.SUSPENDED}".trim(), now)
    return leeches.size
}

fun frequencyOf(fields: String): Int? = runCatching { JSONObject(fields).optString("Frequency").trim().toIntOrNull() }.getOrNull()

fun Srs.setRank(card: Long, rank: Int?) {
    if (rank == null) db.exec("DELETE FROM card_rank WHERE card = ?", arrayOf(card))
    else db.exec("INSERT OR REPLACE INTO card_rank (card, rank) VALUES (?, ?)", arrayOf(card, rank))
}

fun Srs.leechesOncePerDay(now: Long, leechAt: Int) {
    val start = Srs.nextDay(now) - Srs.DAY
    if (meta("leech_day") == "$start") return
    markLeeches(leechAt, now)
    db.exec("INSERT OR REPLACE INTO meta (key, value) VALUES ('leech_day', ?)", arrayOf("$start"))
}

fun Srs.queue(now: Long, limits: ReviewLimits = ReviewLimits()): List<Srs.Card> {
    val start = Srs.nextDay(now) - Srs.DAY
    if (limits.markLeeches) leechesOncePerDay(now, limits.leechAt)
    val counts = dayCounts(now, limits)
    val buried = if (!limits.buryWord) emptySet() else db.query(
        "SELECT DISTINCT c.word FROM revlog r JOIN cards c ON c.id = r.card WHERE r.time >= ? AND r.rating > 0", arrayOf(start)) { it.string(0) }.toSet()
    val reviewedToday = db.query("SELECT DISTINCT card FROM revlog WHERE time >= ? AND rating > 0", arrayOf(start)) { it.long(0) }.toSet()
    fun open(c: Srs.Card) = c.word !in buried || c.id in reviewedToday
    val cols = Srs.CARD_COLS.split(", ").joinToString { "c.$it" }
    val reviews = db.query("SELECT $cols FROM cards c WHERE $LIVE AND c.due IS NOT NULL AND c.due <= ? ORDER BY c.due, c.id", arrayOf(now)) { Srs.card(it) }
        .filter(::open).take(counts.reviewsLeft)
    val fresh = db.query("SELECT $cols FROM cards c WHERE $LIVE AND c.due IS NULL ORDER BY c.created, c.id") { Srs.card(it) }
        .filter(::open)
        .let { all ->
            val ranks = if (limits.byFrequency) db.query("SELECT card, rank FROM card_rank") { it.long(0) to it.int(1) }.toMap() else emptyMap()
            if (limits.byFrequency) all.map { it to (ranks[it.id] ?: frequencyOf(it.fields)) }.sortedWith(compareBy(nullsLast()) { p: Pair<Srs.Card, Int?> -> p.second }).map { it.first } else all
        }
        .distinctBy { it.word }
        .take(counts.newLeft)
    return reviews + fresh
}
