package kumahub.srs

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ReviewQueueTest {
    @TempDir lateinit var dir: File
    private val open = mutableListOf<SqlDb>()
    @AfterEach fun closeAll() { open.forEach { it.close() } }

    private class AsAndroid(val d: SqlDb) : SqlDb by d {
        private fun text(a: Array<Any?>) = Array<Any?>(a.size) { a[it]?.toString() }
        override fun exec(sql: String, args: Array<Any?>) = d.exec(sql, text(args))
        override fun <T> query(sql: String, args: Array<Any?>, row: (SqlRow) -> T): List<T> = d.query(sql, text(args), row)
    }

    private var android = false

    private fun store() = Srs(JdbcSqlDb(File(dir, "q.db")).also { open += it }.let { if (android) AsAndroid(it) else it }, "Tab")

    @Test fun countsAndLeechesAlsoWorkWhenEveryArgumentIsText() {
        android = true
        theDailyCountIsSharedWithOtherDevicesReviews()
        open.forEach { it.close() }; open.clear()
        File(dir, "q.db").delete()
        eightLapsesMakeALeechThatNoLongerShows()
    }

    private val noon = Srs.nextDay(1_765_000_000_000L) - Srs.DAY + 8 * 3_600_000L

    private fun Srs.card(word: String, freq: Int? = null, at: Long) =
        addCard(word, "", "", null, null, null, if (freq == null) """{"Reading":"よ"}""" else """{"Reading":"よ","Frequency":"$freq"}""", "", now = at)

    @Test fun newCardsFollowFrequencyThenMinedOrderAndStopAtTheDailyLimit() {
        val s = store()
        s.card("c", null, noon - 30_000); s.card("a", 500, noon - 20_000); s.card("b", 10, noon - 10_000); s.card("d", null, noon - 5_000)
        assertEquals(listOf("b", "a", "c", "d"), s.queue(noon).map { it.word })
        assertEquals(listOf("c", "a", "b", "d"), s.queue(noon, ReviewLimits(byFrequency = false)).map { it.word })
        assertEquals(listOf("b", "a"), s.queue(noon, ReviewLimits(newPerDay = 2)).map { it.word })
    }

    @Test fun theDailyCountIsSharedWithOtherDevicesReviews() {
        val s = store()
        val cards = (1..5).map { s.card("w$it", it, noon - 60_000 + it) }
        s.rate(cards[0].id, 3, now = noon - 1000)
        s.take(listOf(org.json.JSONObject().put("id", Srs.newId(noon - 500)).put("time", noon - 500).put("ease", 3).put("device", "PC") to cards[1].id))
        val left = s.dayCounts(noon, ReviewLimits(newPerDay = 3))
        assertEquals(2, left.newDone)
        assertEquals(1, left.newLeft)
        assertEquals(listOf("w3"), s.queue(noon, ReviewLimits(newPerDay = 3)).map { it.word })
    }

    @Test fun reviewsStopAtTheMaxAndASiblingWaitsUntilTomorrow() {
        val s = store()
        val yesterday = noon - Srs.DAY
        val old = (1..3).map { s.card("r$it", null, yesterday - 10_000 + it).also { c -> s.rate(c.id, 1, now = yesterday) } }
        assertEquals(3, s.queue(noon, ReviewLimits(newPerDay = 0)).size)
        assertEquals(2, s.queue(noon, ReviewLimits(newPerDay = 0, maxPerDay = 2)).size)
        val twin = s.addCard("r1", "other sentence", "", null, null, null, """{"Reading":"べつ"}""", "", now = noon - 1)
        s.rate(old[0].id, 3, now = noon - 100)
        assertTrue(s.queue(noon).none { it.id == twin.id }, "a new card of a word reviewed today waits")
        assertTrue(s.queue(noon + Srs.DAY).any { it.id == twin.id })
    }

    @Test fun eightLapsesMakeALeechThatNoLongerShows() {
        val s = store()
        val c = s.card("leech", null, noon - 100 * Srs.DAY)
        s.rate(c.id, 3, now = noon - 90 * Srs.DAY)
        repeat(8) { s.rate(c.id, 1, now = noon - (80 - it * 5) * Srs.DAY) }
        s.queue(noon)
        assertTrue("leech" !in s.cardsById(listOf(c.id)).single().tags, "only the hub marks leeches")
        assertTrue(s.queue(noon, ReviewLimits(markLeeches = true)).none { it.id == c.id })
        assertTrue(s.cardsById(listOf(c.id)).single().tags.split(' ').containsAll(listOf("leech", "suspended")))
        assertEquals(0, s.db.query("SELECT COUNT(*) FROM outbox WHERE kind <> 'cards'") { it.int(0) }.first(), "reviews leave no outbox rows")
    }

    @Test fun aLocalRankOrdersNewCardsWithoutTouchingTheCard() {
        val s = store()
        val a = s.addCard("甲", "", "", null, null, null, """{"Frequency":"100"}""", "", now = noon - 10)
        val b = s.addCard("乙", "", "", null, null, null, """{"Frequency":"5"}""", "", now = noon - 5)
        assertEquals(listOf(b.id, a.id), s.queue(noon).map { it.id })
        val before = s.cardsById(listOf(a.id)).single().modified
        s.setRank(a.id, 1)
        assertEquals(listOf(a.id, b.id), s.queue(noon).map { it.id })
        assertEquals(before, s.cardsById(listOf(a.id)).single().modified)
    }

    @Test fun aTvDropsOnlyCardsItsHubConfirmedAndResendsTheRest() {
        val s = store()
        val c = s.addCard("猫", "", "", null, null, null, "{}", "", now = noon)
        val key = PeerSync.keyOf(c)!!
        s.db.exec("DELETE FROM outbox")
        assertEquals(0, s.dropVisiting(emptySet(), 0, "hub"))
        assertEquals(1, s.outboxCards().size, "a card the hub never confirmed goes out again")
        s.held("other", listOf(key))
        s.db.exec("DELETE FROM outbox")
        assertEquals(0, s.dropVisiting(emptySet(), 0, "hub"), "another hub's confirmation doesn't count")
        s.held("hub", listOf(key))
        s.db.exec("DELETE FROM outbox")
        assertEquals(1, s.dropVisiting(emptySet(), 0, "hub"))
        assertTrue(s.cardsById(listOf(c.id)).isEmpty())
    }
}
