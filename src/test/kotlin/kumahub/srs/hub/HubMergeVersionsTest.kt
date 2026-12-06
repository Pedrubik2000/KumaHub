package kumahub.srs.hub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Each part of HubStore.merge: a request that changes only it raises only its version tags; the same request again raises none. */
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
    @Test fun carded() = check("carded", setOf("c:d1"), req("carded" to JSONObject("""{"d1":{"made":5,"n":1}}""")),
        req("carded" to JSONObject("""{"d1":{"made":6,"n":1}}"""))) // made alone is not a change
    @Test fun fsrsAndDevicesBumpNothing() = check("other", emptySet(),
        req("fsrs" to JSONObject("""{"ja":{"retention":0.9}}"""), "model" to "Pixel", "made" to 1), req("fsrs" to JSONObject("""{"ja":{"retention":0.9}}"""), "model" to "Pixel", "made" to 2))
}
