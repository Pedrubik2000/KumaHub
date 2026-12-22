package kumahub.srs

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class PeerSyncApplyTest {
    @TempDir lateinit var dir: File
    private val open = mutableListOf<SqlDb>()
    @AfterEach fun closeAll() { open.forEach { it.close() } }

    private val store by lazy { Srs(JdbcSqlDb(File(dir, "p.db")).also { open += it }, "kumahon tab") }
    private val prefs = HashMap<String, String?>(mapOf(PeerSync.PAIRED to "true", PeerSync.SECRET to "s", PeerSync.DEVICE_NAME to "kumahon tab", PeerSync.HUB to "h:1"))
    private val peer by lazy {
        PeerSync(prefs.asPrefs(), { store }, "m")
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
        assertEquals("E1", JSONObject(File(dir, "parts.json").readText()).getString("epoch"))
        assertEquals("ok: sent 0, took 1", prefs[PeerSync.LAST_RESULT])
    }

    @Test fun whenApplyThrowsMidwaySinceIsNotSaved() {
        card()
        val req = peer.buildRequest(store)
        runCatching { peer.apply(store, answer(JSONArray().put(5)), req) }.also { assertTrue(it.isFailure) }
        assertNull(prefs[PeerSync.SINCE])
        assertNull(prefs[PeerSync.LAST_RESULT])
        assertFalse(File(dir, "parts.json").exists())
    }

    @Test fun failedSettingsSaveLeavesBothCursorsReplayableAcrossRestart() {
        val file = File(dir, "parts.json")
        fun response(version: Int) = answer(JSONArray()).apply {
            getJSONObject("seq").put("top", version)
            getJSONObject("parts").put("w:settings", version)
            put("settings", JSONObject().put("value", version))
            if (version == 2) {
                remove("known")
                put("parts_partial", true)
            }
        }
        peer.apply(store, response(1), peer.buildRequest(store))
        val original = file.readText()
        var attempts = 0
        fun client() = PeerSync(prefs.asPrefs(), { store }, "m", answered = {
            assertEquals(1, JSONObject(prefs[PeerSync.SINCE]!!).getInt("seq"))
            assertEquals(original, file.readText())
            assertEquals(7, it.getJSONObject("known").getJSONObject("ja").getInt("time"))
            assertEquals(2, it.getJSONObject("settings").getInt("value"))
            if (++attempts == 1) throw java.io.IOException("settings write failed")
        }).also { it.partsCache = file }
        val first = client()
        assertThrows(java.io.IOException::class.java) { first.apply(store, response(2), first.buildRequest(store)) }
        fun cursors(p: PeerSync, version: Int) {
            val since = JSONObject(String(p.buildRequest(store).body)).getJSONObject("since")
            assertEquals(version, since.getInt("seq"))
            assertEquals(version, since.getJSONObject("parts").getInt("w:settings"))
        }
        cursors(first, 1)
        val restarted = client()
        cursors(restarted, 1)
        restarted.apply(store, response(2), restarted.buildRequest(store))
        cursors(client(), 2)
        assertEquals(2, attempts)
    }
}
