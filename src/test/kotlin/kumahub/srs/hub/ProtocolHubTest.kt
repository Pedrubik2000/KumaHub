package kumahub.srs.hub

import kumahub.srs.JdbcSqlDb
import kumahub.srs.PeerPrefs
import kumahub.srs.PeerSync
import kumahub.srs.Srs
import kumahub.srs.SqlDb
import kumahub.srs.SyncProtocol
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/** Protocol changes 1, 3 and 5 of the sync plan: `app`, `caps`, reading places in a part, and the newer-part check counting them. */
class ProtocolHubTest {
    @TempDir lateinit var dir: File
    private val open = mutableListOf<SqlDb>()
    private val servers = mutableListOf<HubServer>()
    @AfterEach fun closeAll() { servers.forEach { it.stop() }; open.forEach { it.close() } }

    private fun file(device: String) = JSONObject().put("format", "kumapie-device-1").put("device", device).put("person", "me")
    private fun store() = HubStore(File(dir, "s${System.nanoTime()}.json"), "hub")

    private fun hub(app: String?): HubServer {
        lateinit var s: HubServer
        s = HubServer(HubStore(File(dir, "hub-$app.json"), "kumahon hub", app = app), 0, InetAddress.getLoopbackAddress(), { d, _ -> s.allow(d) })
            .also { it.start(); servers += it }
        return s
    }

    private fun peer(model: String, hub: HubServer, app: String): Pair<PeerSync, MutableMap<String, String?>> {
        val store = Srs(JdbcSqlDb(File(dir, "$app-$model.db")).also { open += it }, model)
        val prefs = HashMap<String, String?>(mapOf(PeerSync.HUB to "127.0.0.1:${hub.localPort}"))
        return PeerSync(object : PeerPrefs { override fun get(k: String) = prefs[k]; override fun put(k: String, v: String?) { prefs[k] = v } }, { store }, model, app) to prefs
    }

    @Test fun aReadingOnlyChangeIsNewerAndOldPartsCompareAsBefore() {
        val s = store()
        fun part(o: String) = file("A").put("progress", JSONObject().put("X", JSONObject(o)))
        fun x(r: JSONObject) = r.getJSONObject("progress").getJSONObject("X")
        // old parts, no read/books: the newer stamp wins, else more watch time
        s.merge(part("""{"pos":{"e":[1,1700000100]},"watch":{"d":10}}"""))
        assertEquals(10, x(s.merge(part("""{"pos":{"e":[1,1700000000]},"watch":{"d":99}}"""))).getJSONObject("watch").getInt("d"))
        assertEquals(20, x(s.merge(part("""{"pos":{"e":[1,1700000100]},"watch":{"d":20}}"""))).getJSONObject("watch").getInt("d"))
        // a reading-only change (ms) beats the part with more watch time
        val read = """"read":{"al:1":{"vol":3,"page":7,"at":1700000200000}}"""
        assertTrue(x(s.merge(part("""{"pos":{"e":[1,1700000100]},"watch":{"d":5},$read}"""))).has("read"))
        // a later seconds stamp (a new mark) still beats a part whose newest stamp is that read (units normalised)
        val r = x(s.merge(part("""{"pos":{"e":[1,1700000100]},"watch":{"d":5},$read,"marked":{"猫":[true,1700000500]}}""")))
        assertTrue(r.getJSONObject("marked").has("猫"))
        // and an older copy of the reading part (books older) does not replace it
        val back = x(s.merge(part("""{"pos":{"e":[1,1700000100]},"watch":{"d":5},"books":{"t:x":{"pos":1,"at":1700000150000}}}""")))
        assertTrue(back.has("read")); assertFalse(back.has("books"))
    }

    @Test fun appCapsAndPlacesTravel() {
        val h = hub("kumahon")
        val (p, prefs) = peer("Tab", h, SyncProtocol.KUMAHON)
        p.places = { mapOf("al:1" to SyncProtocol.readPlace(3.0, 12, 180, 1_700_000_000_000L)) to mapOf("t:x" to SyncProtocol.bookPlace(5_000, 90_000, 1_700_000_000_000L)) }
        p.label = "Galaxy Tab S7+"
        assertTrue(p.pair() is PeerSync.PairState.Paired)
        assertEquals("kumahon", p.hubApp()); assertTrue(p.sendsCards())
        assertTrue(p.sync(), p.status())
        val part = h.store.merge(file("x")).getJSONObject("progress").getJSONObject(p.deviceName())
        assertEquals(180, part.getJSONObject("read").getJSONObject("al:1").getInt("pages"))
        assertEquals(90_000, part.getJSONObject("books").getJSONObject("t:x").getInt("len"))
        val dev = h.store.merge(file("x")).getJSONObject("devices").getJSONObject(p.deviceName())
        assertEquals("kumahon", dev.getString("app")); assertEquals(SyncProtocol.CAPS, dev.getJSONArray("caps").toList())
        assertEquals("Galaxy Tab S7+", dev.getString("label")) // display name travels; the part stays keyed by deviceName()
        assertEquals("kumahon", prefs[PeerSync.HUB_APP])
        assertTrue(prefs[PeerSync.SINCE].orEmpty().let { it.contains("\"seq\"") && it.contains("\"keys\"") }, "seq and the key-set fingerprint are kept")
        p.partsCache = File(dir, "parts-cache.json")
        assertTrue(p.sync(), p.status()) // the second sync sends since and takes a partial answer
        assertTrue(p.sync(), p.status()) // the third sends its part versions too
        assertTrue(org.json.JSONObject(File(dir, "parts-cache.json").readText()).getJSONObject("progress").has(p.deviceName()), "the cache holds full parts")

        // another app on the same hub: no cards; an old hub (no app): no cards either
        val (hoshi, _) = peer("Tab", h, SyncProtocol.HOSHI)
        assertTrue(hoshi.pair() is PeerSync.PairState.Paired)
        assertEquals("hoshi Tab", hoshi.deviceName()); assertEquals("kumahon Tab", p.deviceName())
        assertFalse(hoshi.sendsCards())
        val old = hub(null)
        val (k, _) = peer("Old", old, SyncProtocol.KUMAHON)
        assertTrue(k.pair() is PeerSync.PairState.Paired)
        assertNull(k.hubApp()); assertFalse(k.sendsCards())
    }

    @Test fun thePairAndSyncRepliesCarryAppAndCaps() {
        val h = hub("kumapie")
        fun post(path: String, body: JSONObject, headers: Map<String, String> = emptyMap()) =
            (URL("http://127.0.0.1:${h.localPort}$path").openConnection() as HttpURLConnection).run {
                requestMethod = "POST"; doOutput = true; headers.forEach { (k, v) -> setRequestProperty(k, v) }
                outputStream.use { it.write(body.toString().toByteArray()) }
                JSONObject(String(inputStream.readBytes()))
            }
        val pair = post("/pair", JSONObject().put("device", "Pixel-a1").put("secret", "s".repeat(64)))
        assertEquals("kumapie", pair.getString("app")); assertEquals(SyncProtocol.CAPS, pair.getJSONArray("caps").toList())
        val body = file("Pixel-a1")
        val sync = post("/sync", body, mapOf("X-Device" to "Pixel-a1", "X-Sig" to PeerSync.sign("s".repeat(64), body.toString().toByteArray())))
        assertEquals("kumapie", sync.getString("app")); assertEquals(SyncProtocol.CAPS, sync.getJSONArray("caps").toList())
        // a hub made without an app sends none
        assertFalse(HubStore(File(dir, "n.json"), "hub").merge(file("x")).has("app"))
    }
}
