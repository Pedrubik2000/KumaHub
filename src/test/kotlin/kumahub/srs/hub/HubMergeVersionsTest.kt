package kumahub.srs.hub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class HubMergeVersionsTest {
    @TempDir lateinit var dir: File

    private fun req(vararg parts: Pair<String, Any>) = JSONObject().put("format", "kumapie-device-1").put("device", "d1").put("person", "me").apply { parts.forEach { put(it.first, it.second) } }
    private fun versions(r: JSONObject) = r.getJSONObject("parts").let { p -> p.keys().asSequence().associateWith { p.getLong(it) } }

    private fun check(name: String, tags: Set<String>, first: JSONObject, second: JSONObject = first) {
        val store = HubStore(File(dir, "$name.json"), "hub", person = "me")
        val v0 = versions(store.merge(req()))
        val v1 = versions(store.merge(first))
        assertEquals(tags, v1.filter { (k, v) -> v != v0[k] }.keys, "$name: first merge")
        val v2 = versions(store.merge(second))
        assertEquals(v1, v2, "$name: same part again")
    }

    @Test fun progress() = check("progress", setOf("p:d1"), req("progress" to JSONObject().put("d1", JSONObject("""{"pos":{"ep1":[1,2]}}"""))))
    @Test fun known() = check("known", setOf("w:known"), req("known" to JSONObject("""{"ja":{"time":5,"words":["a"]}}""")))
    @Test fun personal() = check("personal", setOf("w:personal"), req("personal" to JSONArray("""[{"lang":"ja","text":"t","time":5}]""")))
    @Test fun streams() = check("streams", setOf("w:streams"), req("streams" to JSONObject("""{"alone_seen":["e1"]}""")))
    @Test fun settings() = check("settings", setOf("w:settings"), req("settings" to JSONObject("""{"shared.rd":{"v":"k","t":5,"by":"tab"}}""")))
    @Test fun settingsNewestWins() {
        val store = HubStore(File(dir, "s.json"), "hub", person = "me")
        fun s(json: String) = store.merge(req("settings" to JSONObject(json))).getJSONObject("settings")
        s("""{"a":{"v":1,"t":5,"by":"pc"},"b":{"v":1,"t":5,"by":"pc"},"c":{"v":1,"t":5,"by":"pc"}}""")
        val out = s("""{"a":{"v":2,"t":4,"by":"tab"},"b":{"v":2,"t":5,"by":"tab"},"c":{"v":null,"t":6,"by":"aa"},"bad":{"t":9}}""")
        assertEquals(1, out.getJSONObject("a").get("v"))
        assertEquals(2, out.getJSONObject("b").get("v"))
        assertEquals(JSONObject.NULL, out.getJSONObject("c").get("v"))
        assertEquals(false, out.has("bad"))
        assertEquals(out.toString(), HubStore(File(dir, "s.json"), "hub", person = "me").merge(req()).getJSONObject("settings").toString())
    }
    @Test fun onATieABlankNeverBeatsARealValue() {
        val store = HubStore(File(dir, "s.json"), "hub", person = "me")
        fun s(json: String) = store.merge(req("settings" to JSONObject(json))).getJSONObject("settings")
        s("""{"a":{"v":"tok","t":-1,"by":"aa"},"b":{"v":"","t":-1,"by":"zz"},"c":{"v":"x","t":3,"by":"aa"}}""")
        val out = s("""{"a":{"v":"","t":-1,"by":"zz"},"b":{"v":"tok","t":-1,"by":"aa"},"c":{"v":[],"t":3,"by":"zz"},"d":{"v":null,"t":-1,"by":"zz"}}""")
        assertEquals("tok", out.getJSONObject("a").get("v"))
        assertEquals("tok", out.getJSONObject("b").get("v"))
        assertEquals("x", out.getJSONObject("c").get("v"))
        assertEquals(JSONObject.NULL, out.getJSONObject("d").get("v"))
        assertEquals("tok", s("""{"a":{"v":"tok2","t":-1,"by":"a"}}""").getJSONObject("a").get("v"))
        assertEquals("tok3", s("""{"a":{"v":"tok3","t":-1,"by":"zzz"}}""").getJSONObject("a").get("v"))
    }
    @Test fun carded() = check("carded", setOf("c:d1"), req("carded" to JSONObject("""{"d1":{"made":5,"n":1}}""")),
        req("carded" to JSONObject("""{"d1":{"made":6,"n":1}}""")))
    @Test fun fsrsAndDevicesBumpNothing() = check("other", emptySet(),
        req("fsrs" to JSONObject("""{"ja":{"retention":0.9}}"""), "model" to "Pixel", "made" to 1), req("fsrs" to JSONObject("""{"ja":{"retention":0.9}}"""), "model" to "Pixel", "made" to 2))
}
