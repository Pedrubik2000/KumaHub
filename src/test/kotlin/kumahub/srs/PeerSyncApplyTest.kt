package kumahub.srs

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** [PeerSync.apply] driven with a canned answer: no HTTP, an in-memory PeerPrefs and a real store. */
class PeerSyncApplyTest {
    @TempDir lateinit var dir: File
    private val open = mutableListOf<SqlDb>()
    @AfterEach fun closeAll() { open.forEach { it.close() } }

    private val store by lazy { Srs(JdbcSqlDb(File(dir, "p.db")).also { open += it }, "kumahon tab") }
    private val prefs = HashMap<String, String?>(mapOf(PeerSync.PAIRED to "true", PeerSync.SECRET to "s", PeerSync.DEVICE_NAME to "kumahon tab", PeerSync.HUB to "h:1"))
    private val peer by lazy {
        PeerSync(object : PeerPrefs { override fun get(k: String) = prefs[k]; override fun put(k: String, v: String?) { prefs[k] = v } }, { store }, "m")
            .also { it.partsCache = File(dir, "parts.json") }
    }

    private val key = "ja|魔法\tまほう"
    private fun card() = store.addCard("魔法[まほう]", "s", "m", null, null, null, JSONObject().put("Reading", "まほう").toString())

    private fun answer(events: JSONArray) = JSONObject().put("events", events)
        .put("known", JSONObject().put("ja", JSONObject().put("time", 7).put("words", JSONArray(listOf("猫")))))
        .put("seq", JSONObject().put("epoch", "E1").put("top", 4)).put("parts", JSONObject().put("w:known", 1))

    @Test fun anAnswerIsTakenInFullAndSinceIsSavedLast() {
        card()
        peer.apply(store, answer(JSONArray().put(JSONObject().put("id", 1000).put("key", key).put("time", 5).put("ease", 3).put("device", "tablet"))), peer.buildRequest(store))
        assertTrue(1000L in store.revlogIds())
        assertEquals(setOf("猫"), store.sharedWords())
        val since = JSONObject(prefs[PeerSync.SINCE]!!)
        assertEquals("E1", since.getString("epoch")); assertEquals(4, since.getLong("seq")); assertEquals("h:1", since.getString("hub"))
        assertEquals("E1", JSONObject(File(dir, "parts.json").readText()).getString("epoch")) // cache updated
        assertEquals("ok: sent 0, took 1", prefs[PeerSync.LAST_RESULT])
    }

    @Test fun whenApplyThrowsMidwaySinceIsNotSaved() {
        card()
        val req = peer.buildRequest(store)
        // an event that is not an object throws after the cache and the hub app were written, before the events and SINCE
        runCatching { peer.apply(store, answer(JSONArray().put(5)), req) }.also { assertTrue(it.isFailure) }
        assertNull(prefs[PeerSync.SINCE])
        assertNull(prefs[PeerSync.LAST_RESULT])
        assertNotNull(File(dir, "parts.json").takeIf { it.isFile }) // what was written before the throw stays: the next sync claims it
    }
}
