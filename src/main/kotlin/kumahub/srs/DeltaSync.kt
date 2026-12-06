package kumahub.srs

import org.json.JSONArray
import org.json.JSONObject

/**
 * The incremental-sync rules ("send / receive only what changed") of both sides in one place: [PeerSync] (client) and
 * `hub.HubStore` (hub) call these, so a rule is written once. The wire keys and tags below are the protocol: never rename one.
 *
 * Request `since` = `{epoch, seq?, parts?}`: the hub's epoch and event count the client last saw, and the part versions it holds.
 * Answer: `seq {epoch, top}`, `parts` (every version), progress / carded only the newer entries (`parts_partial`), the [WHOLE] parts
 * left out when current, and events from `seq` on (`partial`; only then `reviewed`).
 */
object DeltaSync {
    /** Answer parts sent whole, versioned as "w:<name>" (left out when the client already holds the current one). */
    val WHOLE = listOf("known", "personal", "streams", "reviewed")
    const val REVIEWED = "reviewed"
    /** Version tags: `w:<whole part>`, `p:<device>` (progress entry), `c:<device>` (carded entry). */
    const val PROGRESS = "p"
    const val CARDED = "c"
    fun wholeTag(name: String) = "w:$name"
    /** The progress / carded parts: keyed by device, a partial answer holds only the newer entries. */
    val KEYED = listOf("progress" to PROGRESS, "carded" to CARDED)

    // ---- hub side ----

    /**
     * Fills [out] with the delta answer for [since]. Same epoch + `parts` = whole parts left out when the client holds the current
     * version, only the newer keyed parts (`parts_partial`); same epoch + a `seq` within [arrivals] = only the events after it
     * (`partial`) plus `reviewed`; anything else = everything. [part] gives a whole part's value (lazy: only asked when sent),
     * [keyed] a keyed part's entries, [events] the events from arrival number n (null = all).
     */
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

    // ---- client side ----

    /** `reviewed` belongs to partial events only: a full-events answer carries no reviewed, and its version must not adopt an old one. */
    private fun mine(answer: JSONObject, w: String) = w != REVIEWED || answer.optBoolean("partial")

    /**
     * The `since` to send: our [epoch], the [seq] of the last answer (null = none), and the versions the [cache] holds. A whole part's
     * version is claimed only when the cache holds that part (an older cache may not).
     */
    fun claim(epoch: String, seq: Long?, cache: JSONObject?): JSONObject = JSONObject().put("epoch", epoch).apply {
        seq?.let { put("seq", it) }
        cache?.optJSONObject("parts")?.let { p -> put("parts", JSONObject().also { o -> for (k in p.keys()) if (!k.startsWith("w:") || cache.has(k.removePrefix("w:"))) o.put(k, p.get(k)) }) }
    }

    /**
     * A `parts_partial` answer holds only the changed progress / carded parts: fills in the rest from [sent] (the cache we told the hub
     * we have), so everything below sees full parts. Returns the cache to keep for the next sync ([hub] = the hub it is from), or null
     * when the answer has no epoch or nothing in it is new.
     */
    fun absorb(answer: JSONObject, sent: JSONObject?, hub: String): JSONObject? {
        if (answer.optBoolean("parts_partial") && sent != null) {
            for ((name, _) in KEYED) {
                val full = JSONObject(); val old = sent.optJSONObject(name) ?: JSONObject(); val new = answer.optJSONObject(name) ?: JSONObject()
                for (k in old.keys()) full.put(k, old.get(k))
                for (k in new.keys()) full.put(k, new.get(k))
                answer.put(name, full)
            }
            // whole parts the hub left out (unchanged): the cached ones
            for (w in WHOLE) if (mine(answer, w) && !answer.has(w) && sent.has(w)) answer.put(w, sent.get(w))
        }
        val epoch = answer.optJSONObject("seq")?.optString("epoch") ?: return null
        // nothing new, unless a whole part the cache lacks came (a full answer before left `reviewed` out: keep it now, or it comes every time)
        val lacked = WHOLE.any { w -> mine(answer, w) && answer.has(w) && sent?.has(w) != true }
        if (sent != null && !lacked && epoch == sent.optString("epoch") && answer.optJSONObject("parts")?.toString() == sent.optJSONObject("parts")?.toString()) return null
        return JSONObject().put("hub", hub).put("epoch", epoch).put("parts", answer.optJSONObject("parts") ?: JSONObject())
            .put("progress", answer.optJSONObject("progress") ?: JSONObject()).put("carded", answer.optJSONObject("carded") ?: JSONObject())
            .apply { for (w in WHOLE) if (mine(answer, w)) answer.opt(w)?.let { put(w, it) } }
    }
}
