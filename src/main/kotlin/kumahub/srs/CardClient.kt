package kumahub.srs

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class CardClient(private val prefs: PeerPrefs, private val mediaDir: () -> File, private val log: (String) -> Unit, val today: Boolean = false) {
    @Volatile private var builtAt = 0L

    companion object {
        const val CARDS_REV = "cards_rev"
        const val CARDS_HUB = "cards_hub"
        const val CARDS_UP = 300
        const val MEDIA_UP = "media_up"
        const val MEDIA_DOWN = "media_down"
        const val MEDIA_TRIES = "media_tries"
        const val MAX_WANTED = 20_000
        const val MAX_TRIES = 20
        private val VIDEO = setOf("mp4", "webm", "mkv", "mov", "m4v")

        fun isVideo(name: String) = name.substringAfterLast('.', "").lowercase() in VIDEO

        fun mediaRequest(hub: String, device: String, secret: String, name: String): Pair<String, Map<String, String>>? {
            if (!CardWire.safe(name)) return null
            val path = "/media/get?n=${CardWire.query(name)}"
            return "http://${hub.trim()}$path" to mapOf("X-Device" to device, "X-Sig" to PeerSync.sign(secret, PeerSync.routeBytes(path, ByteArray(0))))
        }
    }

    private fun db(hub: String): String? = prefs.get(CARDS_HUB)?.takeIf { it.substringBefore('|') == hub }?.substringAfter('|')

    private fun rev(hub: String): Long = prefs.get(CARDS_REV)?.toLongOrNull()?.takeIf { db(hub) != null } ?: 0L

    fun request(store: Srs, hub: String): Pair<JSONObject, Map<String, Pair<Long, Long>>> {
        val sent = LinkedHashMap<String, Pair<Long, Long>>()
        val up = JSONArray()
        val revs = store.outboxRevs()
        for (c in store.outboxCards()) {
            if (sent.size >= CARDS_UP) break
            val w = CardWire.of(c) ?: continue
            if (sent.putIfAbsent(w.key, c.id to (revs[c.id] ?: 0L)) != null) continue
            CardWire.unsafe(c.fields).forEach { log("media $it on ${w.key}: name can't travel (path or Windows-forbidden characters, or over 200 UTF-8 bytes)") }
            store.wire(c)?.let(up::put)
        }
        builtAt = System.currentTimeMillis()
        val part = if (today) JSONObject().put("today", true).put("up", up) else JSONObject().put("since", rev(hub)).put("db", db(hub) ?: "").put("up", up)
        return part to sent
    }

    private fun wanted(k: String): LinkedHashSet<String> =
        prefs.get(k)?.let { runCatching { JSONArray(it) }.getOrNull() }?.let { a -> (0 until a.length()).mapTo(LinkedHashSet()) { a.getString(it) } } ?: LinkedHashSet()

    private fun wanted(k: String, names: Set<String>) {
        if (names.size > MAX_WANTED) log("media: ${names.size - MAX_WANTED} names over the list size, fetched on a later full pass")
        prefs.put(k, if (names.isEmpty()) null else JSONArray(names.take(MAX_WANTED)).toString())
    }

    private fun tries(): JSONObject = prefs.get(MEDIA_TRIES)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

    private fun failed(tries: JSONObject, n: String): Boolean {
        val day = System.currentTimeMillis() / 86_400_000L
        val t = tries.optJSONArray(n)
        if (t != null && t.optLong(1) == day) return false
        tries.put(n, JSONArray().put((t?.optInt(0) ?: 0) + 1).put(day))
        return true
    }

    private fun spent(tries: JSONObject, n: String) = (tries.optJSONArray(n)?.optInt(0) ?: 0) >= MAX_TRIES

    fun take(store: Srs, c: JSONObject, sent: Map<String, Pair<Long, Long>>, hub: String): Boolean {
        val ok = c.optJSONArray("ok")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
        store.sentCards(ok.mapNotNull { sent[it] }.toMap())
        val down = c.optJSONArray("today") ?: c.optJSONArray("down") ?: JSONArray()
        val names = LinkedHashSet<String>()
        synchronized(store.mineLock) {
            for (i in 0 until down.length()) {
                val w = down.optJSONObject(i)?.let(CardWire::read) ?: continue
                runCatching {
                    val id = store.putCard(w, tieWins = true) ?: store.cardByKey(w.key, w.word)?.id
                    id?.let { if (store.mergeContexts(it, down.optJSONObject(i).optJSONArray("contexts"), mediaDir()) > 0) store.touchCard(it, outbox = false) }
                    names += CardWire.media(down.optJSONObject(i))
                    val past = down.optJSONObject(i).optJSONArray("history")
                    if (id != null && past != null) store.take(List(past.length()) { past.getJSONObject(it) to id })
                }.onFailure { log("cards: ${w.key} not taken: $it") }
            }
        }
        if (c.has("today")) {
            val keep = (0 until down.length()).mapNotNull { down.optJSONObject(it)?.optString("key") }.toSet()
            store.held(hub, ok + keep)
            store.dropVisiting(keep, builtAt, hub).takeIf { it > 0 }?.let { log("cards: dropped $it done cards") }
        } else { prefs.put(CARDS_REV, c.optLong("rev").toString()); prefs.put(CARDS_HUB, "$hub|${c.optString("db")}") }
        wanted(MEDIA_UP, wanted(MEDIA_UP) + c.optJSONArray("need")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty().filter(CardWire::safe))
        val media = mediaDir()
        wanted(MEDIA_DOWN, wanted(MEDIA_DOWN) + names.filter { !File(media, it).isFile && !(today && isVideo(it)) })
        if (down.length() > 0 || ok.isNotEmpty()) log("cards: sent ${ok.size}, took ${down.length()}")
        return c.optBoolean("more") || sent.size >= CARDS_UP && ok.isNotEmpty()
    }

    fun move(hub: String, device: String, secret: String) {
        val media = mediaDir()
        val tries = tries()
        val up = wanted(MEDIA_UP)
        for (n in up.toList()) {
            val f = File(media, n)
            if (!f.isFile || f.length() > kumahub.srs.hub.HubServer.MAX_BODY || spent(tries, "^$n")) { log("media up $n: ${if (spent(tries, "^$n")) "retries spent" else "not in ${media.path} or too big"}, not sent"); up -= n; tries.remove("^$n"); continue }
            runCatching { PeerSync.open(hub, "/media/put?n=${CardWire.query(n)}", device, secret, f.readBytes()).run { try { check(responseCode == 200) { "put $n: $responseCode" } } finally { disconnect() } } }
                .onSuccess { up -= n; tries.remove("^$n") }.onFailure { if (failed(tries, "^$n")) log("media up $n failed: $it") }
        }
        wanted(MEDIA_UP, up)
        media.mkdirs()
        val down = wanted(MEDIA_DOWN)
        for (n in down.toList()) {
            if (File(media, n).isFile) { down -= n; tries.remove(n); continue }
            if (spent(tries, n)) { down -= n; tries.remove(n); log("media down $n: gave up after $MAX_TRIES days"); continue }
            val tmp = File(media, ".$n.part")
            runCatching {
                val u = PeerSync.open(hub, "/media/get?n=${CardWire.query(n)}", device, secret)
                try {
                    check(u.responseCode == 200) { "get $n: ${u.responseCode}" }
                    u.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    Files.move(tmp.toPath(), File(media, n).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } finally { u.disconnect(); tmp.delete() }
            }.onSuccess { down -= n; tries.remove(n) }.onFailure { if (failed(tries, n)) log("media down $n failed: $it") }
        }
        wanted(MEDIA_DOWN, down)
        prefs.put(MEDIA_TRIES, tries.takeIf { it.length() > 0 }?.toString())
    }
}
