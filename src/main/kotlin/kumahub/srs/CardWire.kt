package kumahub.srs

import org.json.JSONObject

object CardWire {
    data class Wire(
        val key: String, val word: String, val sentence: String, val meaning: String, val fields: String, val tags: String,
        val show: String?, val episode: String?, val scene: Int?, val created: Long, val modified: Long,
    )

    private val AUDIO = Regex("""\[audio:([^\]\r\n]+)]""")
    private val IMG = Regex("""<img[^>]*\bsrc\s*=\s*["']([^"']+)["']""")
    private val BAD = Regex("""[\u0000-\u001f\u007f<>:"/\\|?*]""")

    fun safe(name: String): Boolean = name.isNotEmpty() && name.toByteArray().size <= 200 && name[0] != '.' && name.last() != '.' && name.last() != ' ' && !BAD.containsMatchIn(name)

    fun query(name: String): String = java.net.URLEncoder.encode(name, "UTF-8")

    fun media(fields: String): Set<String> = named(fields).filter(::safe).toSet()

    fun unsafe(fields: String): Set<String> = named(fields).filterNot(::safe).toSet()

    private fun named(fields: String): Sequence<String> {
        val o = runCatching { JSONObject(fields) }.getOrNull() ?: return emptySequence()
        val text = o.keys().asSequence().map { o.optString(it) }.joinToString(" ")
        return AUDIO.findAll(text).map { it.groupValues[1] } + IMG.findAll(text).map { it.groupValues[1] }
    }

    fun media(o: JSONObject): Set<String> = media(o.optString("fields", "{}")) + (o.optJSONArray("contexts")?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.takeUnless { x -> x.isNull("image") }?.optString("image")?.takeIf(::safe) }
    }.orEmpty())

    fun of(c: Srs.Card): Wire? = PeerSync.keyOf(c)?.let { key ->
        Wire(key, c.word, c.sentence, c.meaning, c.fields, c.tags, c.show, c.episode, c.scene, c.created, c.modified)
    }

    fun json(w: Wire): JSONObject = JSONObject().put("key", w.key).put("word", w.word).put("sentence", w.sentence).put("meaning", w.meaning)
        .put("fields", w.fields).put("tags", w.tags).put("show", w.show ?: JSONObject.NULL).put("episode", w.episode ?: JSONObject.NULL)
        .put("scene", w.scene ?: JSONObject.NULL).put("created", w.created).put("modified", w.modified)

    fun read(o: JSONObject): Wire? = runCatching {
        Wire(o.getString("key"), o.getString("word"), o.optString("sentence"), o.optString("meaning"), o.optString("fields", "{}"),
            o.optString("tags"), o.optString("show").takeUnless { o.isNull("show") }, o.optString("episode").takeUnless { o.isNull("episode") },
            if (o.isNull("scene")) null else o.optInt("scene"), o.getLong("created"), o.getLong("modified"))
            .takeIf { PeerSync.keyOf(Srs.Card(0, 0, 0, it.word, "", "", it.fields, "", null, null, null, 0, 0, null, null, null, null)) == it.key }
    }.getOrNull()
}
