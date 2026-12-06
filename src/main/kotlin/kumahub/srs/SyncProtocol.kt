package kumahub.srs

import org.json.JSONObject
import java.text.Normalizer

object SyncProtocol {
    const val KUMAPIE = "kumapie"
    const val KUMAHON = "kumahon"
    const val HOSHI = "hoshi"

    val CAPS = listOf("read", "books", "app")

    fun deviceName(app: String, model: String): String = "$app $model".trim()

    fun sendsCards(hubApp: String?, myApp: String): Boolean = !hubApp.isNullOrEmpty() && hubApp == myApp

    fun toMs(at: Long): Long = if (at in 1 until 100_000_000_000L) at * 1000 else at

    fun itemKey(anilistId: Long?, title: String): String? = if (anilistId != null && anilistId > 0) "al:$anilistId" else normaliseTitle(title).ifEmpty { null }?.let { "t:$it" }

    private val TRAILING = listOf(
        Regex("""\s*[(\[【「『（][^)\]】」』）]*[)\]】」』）]\s*$"""),
        Regex("""\s*第?\s*\d+(\.\d+)?\s*[巻卷話章]\s*$"""),
        Regex("""\s*\b(vol|volume|v|ch|chap|chapter)\.?\s*\d+(\.\d+)?\s*$"""),
    )
    private val NOT_WORD = Regex("""[^\p{L}\p{N}]""")

    fun normaliseTitle(title: String): String {
        var t = Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase().trim()
        while (true) {
            val cut = TRAILING.fold(t) { s, r -> r.replace(s, "") }.trim().trimEnd(',', '-', ':', '・', '、')
            if (cut == t || cut.isEmpty()) break
            t = cut
        }
        return NOT_WORD.replace(t, "")
    }

    data class Newest(val device: String, val place: JSONObject)

    data class Places(val read: Map<String, Newest>, val books: Map<String, Newest>)

    fun merged(progress: JSONObject): Places {
        fun pick(map: String): Map<String, Newest> {
            val out = HashMap<String, Newest>()
            for (d in progress.keys().asSequence().sorted()) {
                val m = progress.optJSONObject(d)?.optJSONObject(map) ?: continue
                for (k in m.keys()) {
                    val p = m.optJSONObject(k) ?: continue
                    val had = out[k]
                    if (had == null || toMs(p.optLong("at")) > toMs(had.place.optLong("at"))) out[k] = Newest(d, p)
                }
            }
            return out
        }
        return Places(pick("read"), pick("books"))
    }

    fun readPlace(vol: Double, page: Int, pages: Int?, at: Long): JSONObject =
        JSONObject().put("vol", vol).put("page", page).apply { pages?.let { put("pages", it) } }.put("at", toMs(at))

    fun bookPlace(pos: Long, len: Long?, at: Long): JSONObject =
        JSONObject().put("pos", pos).apply { len?.let { put("len", it) } }.put("at", toMs(at))
}
