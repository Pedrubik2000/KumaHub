package kumahub.srs

import kumahub.setup.SiblingPull
import org.json.JSONArray
import org.json.JSONObject

object LocalCards {
    const val PORT = 8773
    const val TOKEN = "X-Kumapie-Token"

    const val VERSION = "/version"
    const val HUB = "/hub"
    const val SIBLING = "/sibling"
    const val QUEUE = "/queue"
    const val ANSWER = "/answer"
    const val MINE = "/mine"
    const val STATE = "/state"
    const val ADD_CONTEXT = "/addContext"
    const val IMPORT = "/import"
    const val ANKI = "/anki"
    const val ANKI_PRESET = "/anki-preset"
    const val COLOURS = "/colours"
    const val SETTINGS_PULL = SiblingPull.PATH
    const val UNDO = "/undo"
    const val MEDIA = "/media"
    const val DELETE = "/delete"

    object Provider {
        const val HUB = "hub"
        const val SIBLING = "sibling"
        const val SETTINGS_PULL = "settings-pull"
        const val DUE = "due"
        const val CARD = "card"
        const val CONTEXT = "context"
        const val RATE = "rate"
        const val UNDO = "undo"
        const val MEDIA = "media"
        const val DELETE = "delete"
    }

    data class Hub(val hub: String, val hubApp: String?, val hubName: String?) {
        fun fields(): Map<String, String?> = mapOf("hub" to hub, "hubApp" to hubApp, "hubName" to hubName)

        companion object {
            fun of(get: (String) -> String?): Hub? = get("hub")?.let { Hub(it, get("hubApp"), get("hubName")) }
        }
    }

    data class Sibling(val name: String, val hubName: String?, val hub: String? = null, val hubApp: String? = null) {
        fun fields(): Map<String, String?> = mapOf("name" to name, "hubName" to hubName, "hub" to hub, "hubApp" to hubApp)

        companion object {
            fun of(get: (String) -> String?): Sibling? = get("name")?.let { Sibling(it, get("hubName"), get("hub"), get("hubApp")) }
        }
    }

    data class Context(val time: Long, val title: String?, val volume: String?, val page: Int?, val sentence: String, val image: String?) {
        fun json(): JSONObject = JSONObject().put("time", time).put("title", title ?: JSONObject.NULL).put("volume", volume ?: JSONObject.NULL)
            .put("page", page ?: JSONObject.NULL).put("sentence", sentence).put("image", image ?: JSONObject.NULL)

        companion object {
            fun parse(o: JSONObject): Context {
                val s = text(o)
                return Context(o.optLong("time"), s("title"), s("volume"), if (o.isNull("page")) null else o.optInt("page"), s("sentence").orEmpty(), s("image"))
            }
        }
    }

    fun text(o: JSONObject): (String) -> String? = { k -> if (o.isNull(k)) null else o.optString(k).ifEmpty { null } }

    fun sibling(secret: String): JSONObject = JSONObject().put("secret", secret)

    fun queue(now: Long): JSONObject = JSONObject().put("now", now)

    fun cards(o: JSONObject): List<JSONObject> = o.optJSONArray("cards").let { a -> List(a?.length() ?: 0) { a!!.getJSONObject(it) } }

    fun answer(key: String, word: String, rating: Int, id: Long): JSONObject =
        JSONObject().put("key", key).put("word", word).put("rating", rating).put("timeMs", id / 1000).put("id", id)

    fun mine(card: JSONObject, media: List<String>): JSONObject = JSONObject().put("card", card).put("media", JSONArray(media))

    fun state(word: String, reading: String): JSONObject = JSONObject().put("word", word).put("reading", reading)

    fun addContext(key: String, word: String, context: Context): JSONObject =
        JSONObject().put("key", key).put("word", word).put("context", context.json())

    fun import(cards: List<JSONObject>, reviews: List<JSONObject>, media: List<String>): JSONObject =
        JSONObject().put("cards", JSONArray(cards)).put("reviews", JSONArray(reviews)).put("media", JSONArray(media))

    fun undo(device: String): JSONObject = JSONObject().put("device", device)

    fun delete(key: String, word: String?): JSONObject = JSONObject().put("key", key).put("word", word ?: "")

    fun media(name: String): String = MEDIA + "?name=" + java.net.URLEncoder.encode(name, "UTF-8")

    fun colours(texts: List<String>): JSONObject = JSONObject().put("text", texts.joinToString("\n"))

    fun colourRows(o: JSONObject): List<Triple<Int, Int, String>> =
        o.getJSONArray("rows").let { a -> List(a.length()) { a.getJSONArray(it).let { r -> Triple(r.getInt(0), r.getInt(1), r.getString(2)) } } }

    fun colourRows(rows: List<Triple<Int, Int, String>>): JSONObject =
        JSONObject().put("rows", JSONArray(rows.map { JSONArray(listOf(it.first, it.second, it.third)) }))
}
