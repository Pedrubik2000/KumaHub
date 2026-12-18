package kumahub.settings

import io.kotest.matchers.shouldBe
import kumahub.srs.PeerSync
import kumahub.srs.asPrefs
import kumahub.srs.hub.HubServer
import kumahub.srs.hub.HubStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress

class QuickSettingsTest {
    @TempDir lateinit var dir: File

    private val secret = "ab".repeat(32)
    private var server: HubServer? = null
    private lateinit var store: HubStore
    private val lock = Any()

    @AfterEach fun stop() { server?.stop() }

    private fun hub(): String {
        store = HubStore(File(dir, "hub.json"), "PC").also { it.addPeer("Tab", secret) }
        val s = HubServer(store, 0, InetAddress.getLoopbackAddress())
        s.start(); server = s
        return "127.0.0.1:${s.localPort}"
    }

    private fun prefs(hub: String) = mutableMapOf<String, String?>(
        PeerSync.PAIRED to "true", PeerSync.HUB to hub, PeerSync.SECRET to secret, PeerSync.DEVICE_NAME to "Tab", PeerSync.SINCE to "full-sync-bookmark",
    )

    private fun entry(v: Any, t: Long, by: String) = JSONObject().put("v", v).put("t", t).put("by", by)

    private fun full(device: String) = JSONObject().put("format", HubStore.FORMAT).put("device", device)

    @Test
    fun `a settings-only body changes only the settings on the hub and leaves the full sync's bookmark alone`() {
        val p = prefs(hub())
        store.merge(full("Phone").put("progress", JSONObject().put("Phone", JSONObject().put("made", 5L)))
            .put("events", JSONArray().put(JSONObject().put("id", 7L).put("key", "k").put("time", 1L).put("ease", 3).put("device", "Phone"))))
        val before = store.merge(full("Phone"))
        val got = mutableListOf<JSONObject>()

        QuickSettings.run(p.asPrefs(), { JSONObject().put("shared.theme", entry("dark", 10L, "Tab")) }, { got += it }, lock) shouldBe true

        val after = store.merge(full("Phone"))
        after.getJSONObject("settings").getJSONObject("shared.theme").getString("v") shouldBe "dark"
        after.getJSONObject("progress").toString() shouldBe before.getJSONObject("progress").toString()
        after.getJSONArray("events").toString() shouldBe before.getJSONArray("events").toString()
        p[PeerSync.SINCE] shouldBe "full-sync-bookmark"
        got.single().getJSONObject("shared.theme").getString("v") shouldBe "dark"
    }

    @Test
    fun `nothing newer on the hub means nothing handed in, and another device's change arrives on the next ask`() {
        val p = prefs(hub())
        val got = mutableListOf<JSONObject>()
        QuickSettings.run(p.asPrefs(), { JSONObject() }, { got += it }, lock) shouldBe true
        got.clear()

        QuickSettings.run(p.asPrefs(), { JSONObject() }, { got += it }, lock) shouldBe true
        got.size shouldBe 0

        store.merge(full("Phone").put("settings", JSONObject().put("shared.theme", entry("light", 20L, "Phone"))))
        QuickSettings.run(p.asPrefs(), { JSONObject() }, { got += it }, lock) shouldBe true
        got.single().getJSONObject("shared.theme").getString("v") shouldBe "light"
    }

    @Test
    fun `the second ask sends back no other part`() {
        val p = prefs(hub())
        store.merge(full("Phone").put("progress", JSONObject().put("Phone", JSONObject().put("made", 5L))))
        QuickSettings.run(p.asPrefs(), { JSONObject() }, {}, lock) shouldBe true
        var answer = JSONObject()
        val since = JSONObject(p.getValue(QuickSettings.SINCE)!!)
        QuickSettings.exchange(p.getValue(PeerSync.HUB)!!, "Tab", since.toString(), {}, { JSONObject() }, {}) { body ->
            QuickSettings.http(p.getValue(PeerSync.HUB)!!, "Tab", secret, body)?.also { answer = JSONObject(String(it)) }
        } shouldBe true
        answer.has("settings") shouldBe false
        answer.getJSONObject("progress").length() shouldBe 0
        answer.getJSONArray("events").length() shouldBe 0
    }

    @Test
    fun `an unreachable hub or a wrong secret fails quietly and keeps the state`() {
        val p = prefs("127.0.0.1:1")
        val got = mutableListOf<JSONObject>()
        QuickSettings.run(p.asPrefs(), { JSONObject() }, { got += it }, lock) shouldBe false
        p[QuickSettings.SINCE] shouldBe null

        val q = prefs(hub()).also { it[PeerSync.SECRET] = "cd".repeat(32) }
        QuickSettings.run(q.asPrefs(), { JSONObject().put("shared.theme", entry("dark", 10L, "Tab")) }, { got += it }, lock) shouldBe false
        got.size shouldBe 0
        store.merge(full("Phone")).optJSONObject("settings")?.has("shared.theme") shouldBe false

        val unpaired = prefs(hub()).also { it[PeerSync.PAIRED] = "false" }
        QuickSettings.run(unpaired.asPrefs(), { error("not asked") }, {}, lock) shouldBe false
    }

    @Test
    fun `the gate lets one ask through per minute`() {
        var t = 0L
        val gate = QuickSettings.Gate(60_000) { t }
        gate.pass() shouldBe true
        t = 59_999
        gate.pass() shouldBe false
        t = 60_000
        gate.pass() shouldBe true
    }
}
