package kumahub.srs.hub

import kumahub.srs.PeerSync
import kumahub.srs.SyncProtocol
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/** The hooks kumapie's hub uses on [HubServer]: `gate`, `setup`, `tr`, `merger`, `onChange`, the pairing code with a `pub`, and conflicts. */
class HubHooksTest {
    @TempDir lateinit var dir: File
    private val servers = mutableListOf<HubServer>()
    @AfterEach fun stopAll() { servers.forEach { it.stop() } }

    private fun store(app: String? = SyncProtocol.KUMAPIE) = HubStore(File(dir, "hub.json"), "Hub-1", person = "me", app = app)

    private fun server(store: HubStore = store(), gate: (String) -> HubServer.Reply? = { null }, setup: ((String?, List<String>, String?, ByteArray) -> HubServer.Reply)? = null,
                       tr: (String) -> String = { it }, merger: ((JSONObject) -> JSONObject)? = null, onChange: () -> Unit = {}) =
        HubServer(store, 0, InetAddress.getLoopbackAddress(), gate = gate, setup = setup, tr = tr, merger = merger, onChange = onChange).also { it.start(); servers += it }

    private fun post(s: HubServer, path: String, body: ByteArray, headers: Map<String, String> = emptyMap()): Triple<Int, String, String?> =
        (URL("http://127.0.0.1:${s.localPort}$path").openConnection() as HttpURLConnection).run {
            requestMethod = "POST"; doOutput = true; setFixedLengthStreamingMode(body.size)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            outputStream.use { it.write(body) }
            val code = responseCode
            Triple(code, String((if (code < 400) inputStream else errorStream)?.readBytes() ?: ByteArray(0)), getHeaderField("X-Sig"))
        }

    private fun sync(s: HubServer, device: String, secret: String, body: JSONObject): Triple<Int, String, String?> {
        val b = body.toString().toByteArray()
        return post(s, "/sync", b, mapOf("X-Device" to device, "X-Sig" to PeerSync.sign(secret, b)))
    }

    private fun payload(device: String, app: String = SyncProtocol.KUMAPIE) = JSONObject().put("format", HubStore.FORMAT).put("device", device).put("person", "me").put("app", app)
        .put("progress", JSONObject()).put("events", JSONArray())

    @Test fun theGateAnswersEveryPathBeforeAnythingElse() {
        val s = server(gate = { path -> if (path == "/sync" || path == "/pair") HubServer.Reply(409, "This device syncs with its PC.".toByteArray()) else null })
        assertEquals(409 to "This device syncs with its PC.", post(s, "/pair", "{}".toByteArray()).let { it.first to it.second })
        assertEquals(409, post(s, "/sync", "{}".toByteArray(), mapOf("X-Device" to "x")).first)
        assertEquals(404, post(s, "/other", ByteArray(0)).first)
    }

    @Test fun setupIs404WithoutTheHookAndTheHookGetsEverySecretTheDeviceMaySignWith() {
        val plain = server()
        assertEquals(404, post(plain, "/setup", "{}".toByteArray()).first)
        assertFalse(JSONObject(post(plain, "/pair", JSONObject().put("device", "Tab").put("secret", "s1").toString().toByteArray()).second).getBoolean("setup"))

        val st = HubStore(File(dir, "h2.json"), "Hub-1", app = "kumapie").apply { addPeer("Tab", "old"); addPeer("Tab", "new") }
        var seen: List<String>? = null
        val s = server(store = st, setup = { d, secrets, sig, body -> seen = secrets; HubServer.Reply(200, "$d:$sig:${body.size}".toByteArray(), "z") })
        val r = post(s, "/setup", "abc".toByteArray(), mapOf("X-Device" to "Tab", "X-Sig" to "q"))
        assertEquals(200, r.first); assertEquals("Tab:q:3", r.second); assertEquals("z", r.third)
        assertEquals(listOf("new", "old"), seen)
    }

    @Test fun withTheSetupHookPairSaysSetupTrueAndTheCodeCoversThePub() {
        val s = server(setup = { _, _, _, _ -> HubServer.Reply(200, ByteArray(0)) })
        val r = JSONObject(post(s, "/pair", JSONObject().put("device", "Tab").put("secret", "s1").put("pub", "PUB").toString().toByteArray()).second)
        assertTrue(r.getBoolean("setup")); assertEquals("kumapie", r.getString("app")); assertEquals("Hub-1", r.getString("device"))
        val a = s.waiting().single()
        assertEquals(PeerSync.code("s1", "PUB"), a.code)
        assertNotEquals(PeerSync.code("s1"), a.code)
        assertEquals("PUB", a.pub)
    }

    @Test fun refusalsComeInTheAppsLanguageButTheTwoDevicesTextNeverChanges() {
        val s = server(tr = { "ES:$it" })
        assertEquals("ES:Not paired: allow this device on the other one first.", post(s, "/sync", "{}".toByteArray(), mapOf("X-Device" to "x")).second)
        s.store.addPeer("Tab", "sec")
        assertEquals("ES:Wrong signature: pair the devices again.", post(s, "/sync", "{}".toByteArray(), mapOf("X-Device" to "Tab", "X-Sig" to "bad")).second)
        val ask = { secret: String, pub: String -> post(s, "/pair", JSONObject().put("device", "Phone").put("secret", secret).put("pub", pub).toString().toByteArray()) }
        assertEquals(202, ask("a", "A").first)
        val two = ask("b", "B")
        assertEquals(409, two.first); assertEquals(HubServer.TWO, two.second)
    }

    @Test fun theMergerReplacesTheStoresMergeAndAnErrorIsA422WithItsMessage() {
        val st = store(); st.addPeer("Tab", "sec")
        val s = server(store = st, merger = { req -> if (req.has("boom")) error("no good") else JSONObject().put("x", 1).put("from", req.getString("device")) })
        val ok = sync(s, "Tab", "sec", payload("Tab"))
        assertEquals(200, ok.first); assertEquals(1, JSONObject(ok.second).getInt("x"))
        assertTrue(PeerSync.verify("sec", ok.second.toByteArray(), ok.third))
        val bad = sync(s, "Tab", "sec", payload("Tab").put("boom", 1))
        assertEquals(422, bad.first); assertEquals("no good", bad.second)
    }

    @Test fun conflictsAreKeptUntilDismissedAndOnChangeFiresForEachChange() {
        var changes = 0
        val s = server(onChange = { changes++ })
        val t = 1_000_000L
        assertEquals(202, s.pair("Tab", "a", "A", t).status)
        assertEquals(409, s.pair("Tab", "b", "B", t + 5_000).status)
        assertEquals(setOf("Tab"), s.conflicted(t + 6_000)); assertEquals(setOf("Tab"), s.conflicted())
        assertEquals(409, s.pair("Tab", "c", "C", t + 7_000).status)
        s.dismiss("Tab")
        assertTrue(s.conflicted(t + 8_000).isEmpty())
        assertTrue(changes >= 4)
        assertEquals(setOf<String>(), s.conflicted(t + 700_000))
    }

    @Test fun cardsFromAClientAreNeverKeptOrAnsweredBack() {
        val st = store(); st.addPeer("Tab", "sec")
        val s = server(store = st)
        val cards = JSONObject().put("ja", JSONObject().put("cards", JSONArray().put(JSONObject().put("id", 1).put("word", "犬"))))
        val r = sync(s, "Tab", "sec", payload("Tab", "kumahon").put("cards", cards))
        assertEquals(200, r.first)
        assertFalse(JSONObject(r.second).has("cards"))
        assertFalse(File(dir, "hub.json").readText().contains("犬"))
    }
}
