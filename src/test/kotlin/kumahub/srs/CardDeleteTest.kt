package kumahub.srs

import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class CardDeleteTest {
    @TempDir lateinit var dir: File
    private val open = mutableListOf<SqlDb>()
    @AfterEach fun closeAll() = open.forEach { it.close() }

    @Test fun deleteHidesTheCardKeepsHistoryAndSyncs() {
        val s = Srs(JdbcSqlDb(File(dir, "a.db")).also { open += it }, "tv")
        val c = s.addCard("魔法[まほう]", "s", "m", null, null, null, JSONObject().put("Reading", "まほう").toString(), now = 1_000L)
        s.rate(c.id, 3, now = 2_000L)
        val keep = s.addCard("猫[ねこ]", "s", "m", null, null, null, "{}", now = 1_500L)
        s.db.exec("DELETE FROM outbox")

        assertEquals(c.id, CardDelete.delete(s, c.id, now = 3_000L)!!.id)

        assertNull(s.cardId("魔法[まほう]"))
        assertEquals(listOf(keep.id), s.cards(null).map { it.id })
        assertTrue(CardDelete.deleted(s.card(c.id)!!))
        assertEquals(3_000L, s.card(c.id)!!.modified)
        assertEquals(mapOf(c.id to (1 to 0)), s.counts(listOf(c.id)))
        assertEquals(listOf(c.id), s.db.query("SELECT id FROM outbox WHERE kind = 'cards'") { it.long(0) })
        assertEquals("a ${Srs.DELETED}", CardDelete.tags("a ${Srs.DELETED}"))
        CardDelete.delete(s, c.id, now = 4_000L)
        assertEquals(3_000L, s.card(c.id)!!.modified)
        assertNull(CardDelete.delete(s, 999L))
    }
}
