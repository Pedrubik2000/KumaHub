package kumahub.srs

import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress

class PeerSyncHubTest {
    @TempDir lateinit var dir: File
    private val open = mutableListOf<SqlDb>()
    private val hubs = mutableListOf<HttpServer>()
    @AfterEach fun closeAll() { hubs.forEach { it.stop(0) }; open.forEach { it.close() } }

    private val secret = "s3cret"

    private inner class Hub(var time: Long, var words: Set<String>) {
        var carded: JSONObject? = null
        var stale = false
        var sentCarded: JSONObject? = null
        var sent: JSONObject? = null
        var during: (() -> Unit)? = null
        val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).also { srv ->
            srv.createContext("/sync") { ex ->
                val req = JSONObject(String(ex.requestBody.readBytes()))
                sentCarded = req.optJSONObject("carded"); sent = req
                during?.also { during = null }?.invoke()
                val (t, w) = if (stale) { stale = false; 5L to setOf("x") } else {
                    req.optJSONObject("known")?.optJSONObject("ja")?.let { k ->
                        if (k.getLong("time") > time) { time = k.getLong("time"); words = List(k.getJSONArray("words").length()) { k.getJSONArray("words").getString(it) }.toSet() }
                    }
                    time to words
                }
                val body = JSONObject().put("events", JSONArray())
                    .put("known", JSONObject().put("ja", JSONObject().put("time", t).put("words", JSONArray(w.sorted()))))
                    .apply { carded?.let { put("carded", it) } }.toString().toByteArray()
                ex.responseHeaders.add("X-Sig", PeerSync.sign(secret, body))
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            srv.start(); hubs += srv
        }
    }

    private val store by lazy { Srs(JdbcSqlDb(File(dir, "p.db")).also { open += it }, "kumahon tab") }

    private fun peer(hub: Hub, body: (JSONObject) -> Unit = {}, answered: (JSONObject) -> Unit = {}): PeerSync {
        val m = HashMap<String, String?>(mapOf(PeerSync.PAIRED to "true", PeerSync.SECRET to secret, PeerSync.DEVICE_NAME to "kumahon tab", PeerSync.HUB to "127.0.0.1:${hub.server.address.port}"))
        return PeerSync(m.asPrefs(), { store }, "m", body = body, answered = answered)
    }

    @Test fun theHooksAddPartsAndSeeTheWholeAnswer() {
        val hub = Hub(10, setOf("k"))
        var seen: JSONObject? = null
        syncs(peer(hub, body = { it.put("progress", JSONObject().put("PC", JSONObject().put("made", 3))) }, answered = { seen = it }))
        assertEquals(3, hub.sent!!.getJSONObject("progress").getJSONObject("PC").getInt("made"))
        assertEquals(listOf("k"), seen!!.getJSONObject("known").getJSONObject("ja").getJSONArray("words").toList())
    }

    private fun imp(vararg w: String) = KnownImport(0, w.toSet())

    private fun syncs(p: PeerSync, n: Int = 1) = repeat(n) { assertTrue(p.sync(), p.status()) }

    @Test fun theCardedAnswerIsKeptWithoutOurOwnDevice() {
        val hub = Hub(10, setOf("k"))
        hub.carded = JSONObject()
            .put("tablet", JSONObject().put("made", 5).put("keys", JSONArray(listOf("ja|猫\tねこ"))))
            .put("kumahon tab", JSONObject().put("made", 9).put("keys", JSONArray(listOf("ja|mine"))))
        syncs(peer(hub))
        assertEquals(listOf("猫\tねこ"), store.carded().map { it.first })
    }

    private fun card(w: String, r: String) = store.addCard("$w[$r]", "s", "m", null, null, null, JSONObject().put("Reading", r).toString())

    @Test fun ourOwnCardedGoesOutAsKumapiesKeysAndNeverEchoesOthers() {
        val hub = Hub(10, setOf("k"))
        hub.carded = JSONObject().put("tablet", JSONObject().put("made", 5).put("keys", JSONArray(listOf("ja|他"))))
        card("魔法", "まほう"); card("猫", "ねこ")
        val p = peer(hub)
        val before = System.currentTimeMillis()
        syncs(p, 2)
        val sent = hub.sentCarded!!
        assertEquals(listOf("kumahon tab"), sent.keys().asSequence().toList())
        val mine = sent.getJSONObject("kumahon tab")
        assertTrue(mine.getLong("made") >= before)
        assertEquals(listOf("ja|猫	ねこ", "ja|魔法	まほう"), List(mine.getJSONArray("keys").length()) { mine.getJSONArray("keys").getString(it) })
    }

    @Test fun withoutCardsOurEntryIsStillSentEmpty() {
        val hub = Hub(10, setOf("k"))
        syncs(peer(hub))
        assertEquals(0, hub.sentCarded!!.getJSONObject("kumahon tab").getJSONArray("keys").length())
    }

    @Test fun aStaleAnswerWhileOurListIsPendingKeepsTheDelta() {
        val hub = Hub(10, setOf("k")); val p = peer(hub)
        syncs(p)
        store.replaceJiten(imp("a"), 1, emptyList())
        syncs(p)
        hub.stale = true
        syncs(p)
        assertTrue(store.pendingShared() != null)
        hub.time = System.currentTimeMillis() + 10_000_000; hub.words = setOf("k", "z")
        syncs(p, 2)
        assertEquals(setOf("k", "z", "a"), hub.words)
    }

    @Test fun aWordTheHubAlreadyHadFromAnotherDeviceIsNotClaimedBySlidingDown() {
        val hub = Hub(10, setOf("k")); val p = peer(hub)
        syncs(p)
        store.replaceJiten(imp("a"), 1, emptyList())
        syncs(p)
        hub.time = System.currentTimeMillis() + 10_000_000; hub.words = setOf("k", "a")
        syncs(p)
        store.replaceJiten(imp(), 0, emptyList())
        syncs(p, 3)
        assertEquals(setOf("k", "a"), hub.words)
    }

    @Test fun aSlideDownWhileOurListIsOnItsWayIsAppliedOnceAfterTheHubTookIt() {
        val hub = Hub(10, setOf("k")); val p = peer(hub)
        syncs(p)
        store.replaceJiten(imp("a"), 1, emptyList())
        syncs(p)
        hub.during = { store.replaceJiten(imp(), 0, emptyList()) }
        syncs(p)
        assertEquals(setOf("k", "a"), hub.words)
        syncs(p, 2)
        assertEquals(setOf("k"), hub.words)
        syncs(p)
        assertEquals(setOf("k"), hub.words)
        assertEquals(null, store.pendingShared())
    }
}
