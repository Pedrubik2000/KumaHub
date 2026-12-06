package kumahub.srs

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The store on a real SQLite file through [JdbcSqlDb] (sqlite-jdbc): the path the desktop app takes. */
class SrsStoreTest {
    @TempDir lateinit var dir: File

    private val open = mutableListOf<SqlDb>()

    // Windows can't delete the temp dir while a database file is open.
    @AfterEach fun closeAll() = open.forEach { it.close() }

    private fun store(name: String, device: String) = Srs(JdbcSqlDb(File(dir, "$name.db")).also { open += it }, device)

    private fun mine(s: Srs, now: Long) = s.addCard("魔法[まほう]", "s", "m", null, null, null, JSONObject().put("Reading", "まほう").toString(), now = now)

    @Test fun addRateUndoReplay() {
        val s = store("a", "pc")
        val c = mine(s, 1_000L)
        assertNull(c.due)
        val after = s.rate(c.id, 3, now = 2_000L)
        val rated = s.card(c.id)!!
        assertEquals(after.stability, rated.stability!!, 1e-9)
        assertEquals(2_000L, rated.lastReview)
        assertEquals(mapOf(c.id to (1 to 0)), s.counts())

        assertNull(s.undo(c.id, now = 3_000L)) // back to new
        assertNull(s.card(c.id)!!.stability)
        assertEquals(mapOf(c.id to (0 to 0)), s.counts())

        s.rate(c.id, 3, now = 4_000L)
        s.replayAll() // the cache is what the revlog says
        assertEquals(Srs.replay(listOf(2_000L to 3, 3_000L to 0, 4_000L to 3), s.fsrs)!!.state.stability, s.card(c.id)!!.stability!!, 1e-9)
        assertEquals(3, s.revlogIds().size)
        assertEquals(0, s.contexts(c.id).size)
        s.addContext(c.id, "t", "v", 3, "sentence", null, now = 5_000L)
        assertEquals("sentence", s.contexts(c.id).single().sentence)
    }

    @Test fun reviewCrossesByWordKey() {
        val a = store("a", "tablet")
        val b = store("b", "pc")
        val ca = mine(a, 1_000L)
        val cb = mine(b, 7_000L) // another id, same word
        a.rate(ca.id, 3, now = 10_000L)
        assertNull(b.card(cb.id)!!.stability)

        // What PeerSync.sync sends and picks, without the network.
        val keys = a.cards().associate { it.id to PeerSync.keyOf(it)!! }
        val rows = a.dump().getJSONArray("revlog")
        val events = List(rows.length()) { rows.getJSONObject(it) }.map { r ->
            JSONObject().put("id", r.getLong("id")).put("key", keys.getValue(r.getLong("card"))).put("time", r.getLong("time")).put("ease", r.getInt("rating")).put("device", r.optString("device"))
        }
        val ours = PeerSync.byKey(b.cards().map { it.id to PeerSync.keyOf(it) })
        val take = PeerSync.pick(events, { it.getLong("id") }, { it.getString("key") }, b.revlogIds(), ours)
        assertEquals(1, take.size)
        b.take(take)

        val got = b.card(cb.id)!!
        assertNotNull(got.stability)
        assertEquals(a.card(ca.id)!!.stability!!, got.stability!!, 1e-9)
        assertEquals(10_000L, got.lastReview)
        assertEquals(0, PeerSync.pick(events, { it.getLong("id") }, { it.getString("key") }, b.revlogIds(), ours).size) // taken once
    }

    @Test fun scopedQueriesMatchTheFullOnes() {
        val s = store("scoped", "pc")
        val a = mine(s, 1_000L)
        val b = s.addCard("猫", "s", "m", null, null, null, JSONObject().put("Reading", "ねこ").toString(), now = 2_000L)
        val c = s.addCard("犬", "s", "m", null, null, null, JSONObject().put("Reading", "いぬ").toString(), now = 3_000L)
        s.rate(a.id, 3, now = 4_000L); s.rate(b.id, 1, now = 5_000L); s.rate(b.id, 3, now = 6_000L)
        val timings = mutableListOf<String>()
        s.timing = { timings += it }
        s.rate(c.id, 4, now = 7_000L); s.undo(c.id, now = 8_000L)
        assertEquals(listOf("rate", "undo"), timings.map { it.substringBefore(' ') })

        assertEquals(s.cards().filter { it.note in setOf(a.note, c.note) }, s.cards(setOf(a.note, c.note)))
        assertEquals(emptyList<Srs.Card>(), s.cards(emptyList<Long>()))
        assertEquals(s.cards().filter { it.id == b.id }, s.cardsById(listOf(b.id)))
        assertEquals(s.counts().filterKeys { it in setOf(a.id, b.id) }, s.counts(setOf(a.id, b.id)))
        assertEquals(emptyMap<Long, Pair<Int, Int>>(), s.counts(emptyList<Long>()))
        assertEquals(s.cards().map { Triple(it.id, it.modified, it.due) }.toSet(), s.stamps().toSet())
        assertEquals(s.cards().filter { "魔" in it.word }.sortedBy { it.id }, s.cardsWith("魔"))
        for (now in listOf(0L, 5_000L, Long.MAX_VALUE)) // SQL due() = the old filter and sort
            assertEquals(s.cards().filter { (it.due ?: 0L) <= now }.sortedWith(compareBy({ it.due == null }, { it.due ?: it.created })), s.due(now))
        // a deleted card is in none of them
        s.updateCard(b.id, b.word, b.sentence, b.meaning, b.fields, Srs.DELETED, now = 9_000L)
        assertEquals(emptyList<Srs.Card>(), s.cardsById(listOf(b.id)) + s.cardsWith("猫"))
        assertEquals(false, s.stamps().any { it.first == b.id })
    }

    @Test fun kumapieApi() {
        val s = store("kumapie", "phone")
        val a = mine(s, 1_000L)
        val media = s.addCard("猫", "s", "m", null, null, null, JSONObject().put("Audio", "[audio:x.mp3]").put("Picture", "<img src=x.webp>").toString(), now = 2_000L)
        val gone = s.addCard("猫", "s", "m", null, null, null, now = 500L)
        s.updateCard(gone.id, gone.word, gone.sentence, gone.meaning, gone.fields, Srs.DELETED, now = 3_000L)

        // cards(null) = cards() = every live card
        assertEquals(s.cards(), s.cards(null))
        assertEquals(setOf(a.id, media.id), s.cards(null).map { it.id }.toSet())

        // cardId: exact word, live, lowest id (the deleted 猫 has a lower id)
        assertEquals(media.id, s.cardId("猫"))
        assertEquals(a.id, s.cardId("魔法[まほう]"))
        assertNull(s.cardId("魔法"))

        // dueCount: never-rated count as due; withMedia keeps only cards with audio and picture
        assertEquals(2, s.dueCount(0L))
        assertEquals(1, s.dueCount(0L, withMedia = true))
        var rated = 0
        s.onRated = { rated++ }
        s.rate(media.id, 3, now = 4_000L)
        assertEquals(1, rated)
        assertEquals(0, s.dueCount(5_000L, withMedia = true))
        assertEquals(1, s.dueCount(s.card(media.id)!!.due!!, withMedia = true))
        assertEquals(1, s.dueCount(s.card(media.id)!!.due!!, reviewedOnly = true))
        assertEquals(0, s.dueCount(0L, reviewedOnly = true))
        // dueCounts = both counts in one query, the same numbers
        for (t in listOf(0L, 5_000L, s.card(media.id)!!.due!!)) for (m in listOf(false, true))
            assertEquals(DueCounts(s.dueCount(t, m), s.dueCount(t, m, reviewedOnly = true)), s.dueCounts(t, m))
        s.undo(media.id, now = 6_000L)
        assertEquals(2, rated)
        s.onRated = { error("callback failed") }
        s.rate(a.id, 3, now = 7_000L) // the rating stands: the failing callback is swallowed
        assertNotNull(s.card(a.id)!!.stability)

        // reloadFsrs: meta written through db is read again
        val before = s.fsrs
        s.db.exec("INSERT OR REPLACE INTO meta (key, value) VALUES ('retention', ?)", arrayOf(JSONObject().put(Srs.LANG, 0.8).toString()))
        assertEquals(before, s.fsrs) // cached
        s.reloadFsrs()
        assertEquals(0.8, s.fsrs.retention, 1e-9)
    }
}
