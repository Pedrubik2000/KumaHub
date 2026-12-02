package kumahub.srs

import org.json.JSONObject
import java.text.Normalizer

/**
 * The additive parts of `kumapie-device-1` that every app shares (sync plan, protocol changes 1-5): the `app` and `caps` keys, device
 * names per app, reading places (`read` / `books` inside a device's progress part), item keys and the merged view of places.
 *
 * Places: `read` = manga, `{itemKey: {vol, page, pages?, at}}`; `books` = novels, `{itemKey: {pos, len?, at}}` (`pos` = character
 * offset). `at` is in **ms**; kumapie's own stamps are epoch seconds, so every comparison goes through [toMs].
 */
object SyncProtocol {
    const val KUMAPIE = "kumapie"
    const val KUMAHON = "kumahon"
    const val HOSHI = "hoshi"

    /** What this build of the library understands; sent by clients and hubs as `caps`. */
    val CAPS = listOf("read", "books", "app")

    /** This device's name on the hub for [app] ("kumahon Pixel 8a", "hoshi SM-T970"). kumapie keeps its own `Model-xxxxxx` names. */
    fun deviceName(app: String, model: String): String = "$app $model".trim()

    /** A client sends `cards` only to a hub of its own app; a hub without `app` (an old one) counts as another app. */
    fun sendsCards(hubApp: String?, myApp: String): Boolean = !hubApp.isNullOrEmpty() && hubApp == myApp

    /** A stamp in ms: values below 10^11 are epoch seconds (kumapie's) and are multiplied by 1000; 0 and ms stay as they are. */
    fun toMs(at: Long): Long = if (at in 1 until 100_000_000_000L) at * 1000 else at

    /** The item a place belongs to: `al:<AniList id>` when known, else `t:<normalised title>` (jefe's decision 3). */
    /** null when there's no id and the title has no letters or digits: such items get no shared place (all would collide on "t:"). */
    fun itemKey(anilistId: Long?, title: String): String? = if (anilistId != null && anilistId > 0) "al:$anilistId" else normaliseTitle(title).ifEmpty { null }?.let { "t:$it" }

    private val TRAILING = listOf(
        Regex("""\s*[(\[【「『（][^)\]】」』）]*[)\]】」』）]\s*$"""), // "(light novel)", "【完】", "[raw]"
        Regex("""\s*第?\s*\d+(\.\d+)?\s*[巻卷話章]\s*$"""), // "第1巻", "3巻", "第12話"
        Regex("""\s*\b(vol|volume|v|ch|chap|chapter)\.?\s*\d+(\.\d+)?\s*$"""), // "vol. 3", "Chapter 12" ("Part 7" / "Book 2" stay: often different works, e.g. JoJo parts)
    )
    private val NOT_WORD = Regex("""[^\p{L}\p{N}]""")

    /**
     * A title as an item key: NFKC, lowercase, trailing volume/chapter marks and bracketed notes taken off (repeatedly), then every
     * character that is not a letter or a digit dropped. "Sousou no Frieren, Vol. 3" and "sousou no frieren" give the same key.
     */
    fun normaliseTitle(title: String): String {
        var t = Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase().trim()
        while (true) {
            val cut = TRAILING.fold(t) { s, r -> r.replace(s, "") }.trim().trimEnd(',', '-', ':', '・', '、')
            if (cut == t || cut.isEmpty()) break
            t = cut
        }
        return NOT_WORD.replace(t, "")
    }

    /** One place in a device's part, as the newest across devices: [device] whose part it came from. */
    data class Newest(val device: String, val place: JSONObject)

    data class Places(val read: Map<String, Newest>, val books: Map<String, Newest>)

    /**
     * The merged view of every device's places (jefe's decision 2: newest `at` wins; equal `at`: the smaller device name, so every
     * device computes the same). Computed by the reader from `progress` (device -> part); never written back into any part.
     */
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

    /** A manga place for a part's `read` map: [vol] = chapter/volume number, [page] 0-based, [at] in ms (a seconds stamp is turned into ms). */
    fun readPlace(vol: Double, page: Int, pages: Int?, at: Long): JSONObject =
        JSONObject().put("vol", vol).put("page", page).apply { pages?.let { put("pages", it) } }.put("at", toMs(at))

    /** A novel place for a part's `books` map: [pos] = character offset, [len] = the book's length in characters when known. */
    fun bookPlace(pos: Long, len: Long?, at: Long): JSONObject =
        JSONObject().put("pos", pos).apply { len?.let { put("len", it) } }.put("at", toMs(at))
}
