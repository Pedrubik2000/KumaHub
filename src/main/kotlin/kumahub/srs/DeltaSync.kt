package kumahub.srs

import org.json.JSONArray
import org.json.JSONObject

object DeltaSync {
    val WHOLE = listOf("known", "personal", "streams", "settings", "reviewed")
    const val REVIEWED = "reviewed"
    const val PROGRESS = "p"
    const val CARDED = "c"
    fun wholeTag(name: String) = "w:$name"
    val KEYED = listOf("progress" to PROGRESS, "carded" to CARDED)


    fun select(
        out: JSONObject, since: JSONObject?, epoch: String, partVer: Map<String, Long>, arrivals: Int,
        part: (String) -> Any, keyed: (String) -> JSONObject, events: (Int?) -> JSONArray,
    ) {
        val mine = since?.takeIf { it.optString("epoch") == epoch }
        val have = mine?.optJSONObject("parts")
        fun whole(name: String) { if (have == null || (partVer[wholeTag(name)] ?: Long.MAX_VALUE) > have.optLong(wholeTag(name), -1)) out.put(name, part(name)) }
        for (w in WHOLE) if (w != REVIEWED) whole(w)
        for ((name, tag) in KEYED) out.put(name, JSONObject().also { o ->
            val all = keyed(name)
            for (k in all.keys()) if (have == null || (partVer["$tag:$k"] ?: Long.MAX_VALUE) > have.optLong("$tag:$k", -1)) o.put(k, all.get(k))
        })
        if (have != null) out.put("parts_partial", true)
        out.put("parts", JSONObject(partVer as Map<*, *>))
        val from = mine?.optLong("seq", -1)?.takeIf { it in 0..arrivals.toLong() }
        out.put("events", events(from?.toInt()))
        if (from != null) { out.put("partial", true); whole(REVIEWED) }
    }


    private fun mine(answer: JSONObject, w: String) = w != REVIEWED || answer.optBoolean("partial")

    fun claim(epoch: String, seq: Long?, cache: JSONObject?): JSONObject = JSONObject().put("epoch", epoch).apply {
        seq?.let { put("seq", it) }
        cache?.optJSONObject("parts")?.let { p -> put("parts", JSONObject().also { o -> for (k in p.keys()) if (!k.startsWith("w:") || cache.has(k.removePrefix("w:"))) o.put(k, p.get(k)) }) }
    }

    fun absorb(answer: JSONObject, sent: JSONObject?, hub: String): JSONObject? {
        if (answer.optBoolean("parts_partial") && sent != null) {
            for ((name, _) in KEYED) {
                val full = JSONObject(); val old = sent.optJSONObject(name) ?: JSONObject(); val new = answer.optJSONObject(name) ?: JSONObject()
                for (k in old.keys()) full.put(k, old.get(k))
                for (k in new.keys()) full.put(k, new.get(k))
                answer.put(name, full)
            }
            for (w in WHOLE) if (mine(answer, w) && !answer.has(w) && sent.has(w)) answer.put(w, sent.get(w))
        }
        val epoch = answer.optJSONObject("seq")?.optString("epoch") ?: return null
        val lacked = WHOLE.any { w -> mine(answer, w) && answer.has(w) && sent?.has(w) != true }
        if (sent != null && !lacked && epoch == sent.optString("epoch") && answer.optJSONObject("parts")?.toString() == sent.optJSONObject("parts")?.toString()) return null
        return JSONObject().put("hub", hub).put("epoch", epoch).put("parts", answer.optJSONObject("parts") ?: JSONObject())
            .put("progress", answer.optJSONObject("progress") ?: JSONObject()).put("carded", answer.optJSONObject("carded") ?: JSONObject())
            .apply { for (w in WHOLE) if (mine(answer, w)) answer.opt(w)?.let { put(w, it) } }
    }
}
