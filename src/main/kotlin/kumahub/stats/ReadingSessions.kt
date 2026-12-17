package kumahub.stats

import org.json.JSONObject

object ReadingSessions {
    const val KEY = "sessions"

    data class Session(
        val device: String,
        val start: Long,
        val end: Long,
        val ms: Long,
        val chars: Int,
        val pages: Int,
        val title: String,
        val volume: String,
        val media: Long? = null,
    ) {
        val id get() = id(device, start)

        fun json(): JSONObject = JSONObject().put("device", device).put("start", start).put("end", end).put("ms", ms)
            .put("chars", chars).put("pages", pages).put("title", title).put("volume", volume).apply { media?.let { put("media", it) } }

        companion object {
            fun of(o: JSONObject, device: String? = null): Session? {
                val d = o.optString("device").ifEmpty { device ?: return null }
                val start = o.optLong("start", -1).takeIf { it > 0 } ?: return null
                return Session(
                    d, start, maxOf(start, o.optLong("end", start)), maxOf(0, o.optLong("ms")), maxOf(0, o.optInt("chars")), maxOf(0, o.optInt("pages")),
                    o.optString("title"), o.optString("volume"), o.optLong("media", 0).takeIf { it > 0 },
                )
            }
        }
    }

    fun id(device: String, start: Long) = "$device:$start"

    fun part(own: Collection<Session>): JSONObject = JSONObject().also { o -> own.forEach { o.put(it.id, it.json()) } }

    fun addTo(body: JSONObject, device: String, own: Collection<Session>) {
        if (own.isEmpty()) return
        val progress = body.optJSONObject("progress") ?: JSONObject().also { body.put("progress", it) }
        val mine = progress.optJSONObject(device) ?: JSONObject().also { progress.put(device, it) }
        mine.put(KEY, part(own.filter { it.device == device }))
    }

    fun others(answer: JSONObject, device: String): List<Session> {
        val progress = answer.optJSONObject("progress") ?: return emptyList()
        val out = LinkedHashMap<String, Session>()
        for (d in progress.keys().asSequence().sorted()) {
            if (d == device) continue
            val m = progress.optJSONObject(d)?.optJSONObject(KEY) ?: continue
            for (k in m.keys()) {
                val s = m.optJSONObject(k)?.let { Session.of(it, d) } ?: continue
                val had = out[s.id]
                if (had == null || s.end > had.end) out[s.id] = s
            }
        }
        return out.values.sortedBy { it.start }
    }

    fun latest(part: JSONObject?): Long {
        var t = 0L
        part?.optJSONObject(KEY)?.let { o -> for (k in o.keys()) t = maxOf(t, o.optJSONObject(k)?.optLong("end") ?: 0) }
        return t
    }
}
