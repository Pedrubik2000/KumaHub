package kumahub.srs.hub

import kumahub.srs.CardWire
import kumahub.srs.ReviewLimits
import kumahub.srs.Srs
import kumahub.srs.queue
import kumahub.srs.cardByKey
import kumahub.srs.cardsId
import kumahub.srs.changedSince
import kumahub.srs.putCard
import kumahub.srs.topRev
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class CardHub(private val srs: () -> Srs, val media: File, private val log: (String) -> Unit = {}, private val limits: () -> ReviewLimits = { ReviewLimits() }) {
    companion object {
        const val PAGE = 300
        const val MAX_MEDIA = HubServer.MAX_BODY
    }

    fun merge(req: JSONObject, answer: JSONObject) {
        val c = req.optJSONObject("cards") ?: return
        val from = req.optString("device")
        val store = srs()
        val id = store.cardsId()
        val since = if (c.optString("db") == id) c.optLong("since", 0) else 0L
        val ok = JSONArray()
        val back = JSONArray()
        val need = LinkedHashSet<String>()
        val up = c.optJSONArray("up") ?: JSONArray()
        synchronized(store.mineLock) {
            for (i in 0 until up.length()) {
                val w = up.optJSONObject(i)?.let(CardWire::read) ?: continue
                runCatching {
                    if (store.putCard(w) == null) store.cardByKey(w.key, w.word)?.let(CardWire::of)?.let { back.put(CardWire.json(it)) }
                    ok.put(w.key)
                    CardWire.media(w.fields).filterNot { File(media, it).isFile }.forEach(need::add)
                }.onFailure { log("cards: ${w.key} from $from not stored: $it") }
            }
        }
        if (c.optBoolean("today")) {
            val today = store.queue(System.currentTimeMillis(), limits()).mapNotNull(CardWire::of)
            answer.put("cards", JSONObject().put("db", id).put("today", JSONArray(today.map(CardWire::json))).put("need", JSONArray(need)).put("ok", ok))
            log("cards: $from (today) sent ${up.length()}, got ${today.size}")
            return
        }
        val top = store.topRev()
        val down = store.changedSince(since, top, PAGE)
        val more = down.size == PAGE
        down.forEach { (card, _) -> CardWire.of(card)?.let { back.put(CardWire.json(it)) } }
        answer.put("cards", JSONObject().put("db", id)
            .put("rev", if (more) down.last().second else top)
            .put("more", more)
            .put("down", back)
            .put("need", JSONArray(need)).put("ok", ok))
        if (up.length() > 0 || down.isNotEmpty()) log("cards: $from sent ${up.length()}, got ${back.length()}, hub needs ${need.size} files")
    }

    fun routes(server: HubServer) {
        server.route("/media/get") { call ->
            val f = call.query["n"]?.takeIf(CardWire::safe)?.let { File(media, it) }
            if (f == null || !f.isFile) HubServer.Reply(404, ByteArray(0)) else HubServer.Reply(200, ByteArray(0), file = f)
        }
        server.route("/media/put", MAX_MEDIA) { call ->
            val n = call.query["n"]?.takeIf(CardWire::safe) ?: return@route HubServer.Reply(400, ByteArray(0))
            media.mkdirs()
            val target = File(media, n)
            if (!target.isFile) {
                val tmp = File.createTempFile(".$n.", ".part", media)
                try {
                    tmp.writeBytes(call.body)
                    runCatching { Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE) }
                } finally { tmp.delete() }
            }
            HubServer.Reply(if (target.isFile) 200 else 500, ByteArray(0))
        }
    }
}
