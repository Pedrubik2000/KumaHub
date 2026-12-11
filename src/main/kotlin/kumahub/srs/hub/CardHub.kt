package kumahub.srs.hub

import kumahub.srs.CardWire
import kumahub.srs.Srs
import kumahub.srs.changedSince
import kumahub.srs.putCard
import kumahub.srs.topRev
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class CardHub(private val srs: () -> Srs, val media: File, private val log: (String) -> Unit = {}) {
    companion object {
        const val PAGE = 300
        const val MAX_MEDIA = HubServer.MAX_BODY
    }

    fun merge(req: JSONObject, answer: JSONObject) {
        val c = req.optJSONObject("cards") ?: return
        val from = req.getString("device")
        val store = srs()
        val ok = JSONArray()
        val need = LinkedHashSet<String>()
        val up = c.optJSONArray("up") ?: JSONArray()
        synchronized(store.mineLock) {
            for (i in 0 until up.length()) {
                val w = up.optJSONObject(i)?.let(CardWire::read) ?: continue
                store.putCard(w, from)
                ok.put(w.key)
                CardWire.media(w.fields).filterNot { File(media, it).isFile }.forEach(need::add)
            }
        }
        val top = store.topRev()
        val down = store.changedSince(c.optLong("since", 0), top, from, PAGE)
        val more = down.size == PAGE
        answer.put("cards", JSONObject()
            .put("rev", if (more) down.last().second else top)
            .put("more", more)
            .put("down", JSONArray(down.mapNotNull { (card, _) -> CardWire.of(card)?.let(CardWire::json) }))
            .put("need", JSONArray(need)).put("ok", ok))
        if (up.length() > 0 || down.isNotEmpty()) log("cards: $from sent ${up.length()}, got ${down.size}, hub needs ${need.size} files")
    }

    fun routes(server: HubServer) {
        server.route("/media/get") { call ->
            val f = call.query["n"]?.takeIf(CardWire::safe)?.let { File(media, it) }
            if (f == null || !f.isFile) HubServer.Reply(404, ByteArray(0)) else HubServer.Reply(200, ByteArray(0), file = f)
        }
        server.route("/media/put", MAX_MEDIA) { call ->
            val n = call.query["n"]?.takeIf(CardWire::safe) ?: return@route HubServer.Reply(400, ByteArray(0))
            media.mkdirs()
            val tmp = File(media, ".$n.part")
            tmp.writeBytes(call.body)
            Files.move(tmp.toPath(), File(media, n).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            HubServer.Reply(200, ByteArray(0))
        }
    }
}
