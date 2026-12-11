package kumahub.srs

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

interface PeerPrefs {
    fun get(k: String): String?
    fun put(k: String, v: String?)
}

class PeerSync(
    private val prefs: PeerPrefs,
    private val openStore: () -> Srs,
    private val model: String,
    val app: String = SyncProtocol.KUMAHON,
    private val log: (String) -> Unit = {},
    private val body: (JSONObject) -> Unit = {},
    private val answered: (JSONObject) -> Unit = {},
    private val media: java.io.File? = null,
) {
    companion object {
        const val DEFAULT_HUB = "127.0.0.1:47823"

        const val HUB = "hub"
        const val SECRET = "secret"
        const val PAIRED = "paired"
        const val NAME = "name"
        const val DEVICE_NAME = "device_name"
        const val LAST_TIME = "last_time"
        const val LAST_RESULT = "last_result"
        const val PENDING_HUB = "pending_hub"
        const val PENDING_SECRET = "pending_secret"
        const val HUB_APP = "hub_app"
        const val SINCE = "since"
        const val CARDS_REV = "cards_rev"
        const val CARDS_HUB = "cards_hub"
        const val CARDS_UP = 300
        private const val FORMAT = "kumapie-device-1"
        private val lock = Any()


        fun code(secret: String, pub: String = ""): String = BigInteger(1, mac(secret, "pair".toByteArray() + pub.toByteArray())).mod(BigInteger.valueOf(10_000)).toString().padStart(4, '0')

        fun sign(secret: String, body: ByteArray): String = mac(secret, body).joinToString("") { "%02x".format(it) }

        fun verify(secret: String, body: ByteArray, sig: String?): Boolean =
            sig != null && MessageDigest.isEqual(sign(secret, body).toByteArray(), sig.toByteArray())

        fun routeBytes(path: String, body: ByteArray): ByteArray = "$path\n".toByteArray() + body

        fun newSecret(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

        fun open(address: String, path: String, device: String, secret: String, body: ByteArray? = null, from: Long = 0): HttpURLConnection =
            (URL("http://${address.trim()}$path").openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 120_000
                setRequestProperty("X-Device", device)
                setRequestProperty("X-Sig", sign(secret, routeBytes(path, body ?: ByteArray(0))))
                if (from > 0) setRequestProperty("Range", "bytes=$from-")
                if (body != null) { requestMethod = "POST"; doOutput = true; setFixedLengthStreamingMode(body.size); outputStream.use { it.write(body) } }
            }

        fun pairPeer(address: String, me: kumahub.srs.hub.HubStore, secret: String): PairState = try {
            val a = post("http://${address.trim()}/pair", JSONObject().put("device", me.hubName).put("secret", secret).toString().toByteArray(), emptyMap())
            when (a.status) {
                200 -> JSONObject(String(a.body)).getString("device").let { me.addPeer(it, secret); PairState.Paired(it) }
                202 -> PairState.Waiting(code(secret))
                else -> PairState.Failed(String(a.body).ifBlank { "answered ${a.status}" })
            }
        } catch (e: Exception) { PairState.Failed("Can't reach $address: ${e.message ?: e}") }

        private fun mac(secret: String, data: ByteArray) =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256")) }.doFinal(data)

        fun byKey(cards: Collection<Pair<Long, String?>>): Map<String, Long> = HashMap<String, Long>().also { m ->
            for ((id, key) in cards.sortedBy { it.first }) if (key != null) m.putIfAbsent(key, id)
        }

        fun <E> pick(events: List<E>, id: (E) -> Long, key: (E) -> String, have: Set<Long>, cards: Map<String, Long>): List<Pair<E, Long>> =
            events.filter { id(it) >= 0 && id(it) !in have }.mapNotNull { e -> cards[key(e)]?.let { e to it } }

        fun keyOf(card: Srs.Card): String? =
            WordKey.cardKey(card.word, runCatching { JSONObject(card.fields).optString("Reading") }.getOrDefault(""))

        fun progress(marks: Map<String, Pair<Boolean, Long>>, device: String, read: Map<String, JSONObject> = emptyMap(), books: Map<String, JSONObject> = emptyMap()): JSONObject? {
            if (marks.isEmpty() && read.isEmpty() && books.isEmpty()) return null
            val marked = JSONObject()
            for ((w, m) in marks) marked.put(w, JSONArray().put(m.first).put(m.second))
            val part = JSONObject().put("pos", JSONObject()).put("watch", JSONObject()).put("lookups", JSONObject()).put("marked", marked)
            if (read.isNotEmpty()) part.put("read", JSONObject(read))
            if (books.isNotEmpty()) part.put("books", JSONObject(books))
            return JSONObject().put(device, part)
        }

        fun own(device: String, keys: Collection<String>, made: Long = System.currentTimeMillis()): JSONObject =
            JSONObject().put(device, JSONObject().put("made", made).put("keys", JSONArray(keys.distinct().sorted())))

        const val UPLOAD_MARGIN_MS = 10 * 60_000L

        fun older(rows: List<JSONObject>, cut: Long): String = rows.map { it.getLong("id") }.filter { it < cut }.let { "${it.size}:${it.sum()}" }

        fun isLocalHub(hub: String): Boolean = hub.trim().substringBefore(':').lowercase().let { it == "127.0.0.1" || it == "localhost" }

        private class Answer(val status: Int, val body: ByteArray, val sig: String?)

        private fun post(url: String, body: ByteArray, headers: Map<String, String>): Answer = (URL(url).openConnection() as HttpURLConnection).run {
            try {
                connectTimeout = 5_000
                readTimeout = 120_000
                requestMethod = "POST"
                doOutput = true
                setFixedLengthStreamingMode(body.size)
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                outputStream.use { it.write(body) }
                val code = responseCode
                Answer(code, (if (code < 400) inputStream else errorStream)?.use { it.readBytes() } ?: ByteArray(0), getHeaderField("X-Sig"))
            } finally { disconnect() }
        }
    }

    sealed interface PairState {
        data class Paired(val name: String) : PairState
        data class Waiting(val code: String) : PairState
        data class Failed(val why: String) : PairState
    }

    private fun fullParts(answer: JSONObject, sent: JSONObject?, file: java.io.File) {
        val o = DeltaSync.absorb(answer, sent, hub()) ?: return
        runCatching {
            file.absoluteFile.parentFile?.mkdirs()
            val tmp = java.io.File(file.absoluteFile.parentFile, file.name + ".tmp")
            tmp.writeText(o.toString(), Charsets.UTF_8)
            java.nio.file.Files.move(tmp.toPath(), file.absoluteFile.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }.onSuccess { partsMem = file to o }.onFailure { file.delete(); partsMem = null }
    }


    fun deviceName(): String {
        prefs.get(DEVICE_NAME)?.ifBlank { null }?.let { return it }
        val name = if (paired()) app else SyncProtocol.deviceName(app, model)
        prefs.put(DEVICE_NAME, name)
        return name
    }

    fun hub(): String = prefs.get(HUB)?.ifBlank { null } ?: DEFAULT_HUB

    @Volatile var places: (() -> Pair<Map<String, JSONObject>, Map<String, JSONObject>>)? = null

    @Volatile var label: String? = null

    @Volatile var partsCache: java.io.File? = null
    @Volatile private var partsMem: Pair<java.io.File, JSONObject>? = null
    @Volatile private var knownSig: String? = null

    fun hubApp(): String? = prefs.get(HUB_APP)?.ifBlank { null }

    fun sendsCards(): Boolean = SyncProtocol.sendsCards(hubApp(), app)

    fun setHub(address: String) { prefs.put(HUB, address.trim()); prefs.put(HUB_APP, null) }

    fun paired(): Boolean = prefs.get(PAIRED) == "true"

    fun lastSyncTime(): Long = prefs.get(LAST_TIME)?.toLongOrNull() ?: 0L

    fun status(): String {
        val result = prefs.get(LAST_RESULT).orEmpty()
        val secret = prefs.get(SECRET)
        if (!paired()) return when {
            result.isNotEmpty() -> result
            secret != null -> "Waiting: on kumapie tap Allow ${deviceName()}, code ${code(secret)}, then tap here again"
            else -> "Not paired: tap to pair"
        }
        val time = prefs.get(LAST_TIME)?.toLongOrNull() ?: 0L
        val last = if (time == 0L) "none yet" else "${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(time)}: $result"
        return "Paired with ${prefs.get(NAME) ?: "kumapie"}. Last sync $last"
    }

    private fun say(result: String?) {
        if (result == null) { prefs.put(LAST_RESULT, null); prefs.put(LAST_TIME, null) }
        else { prefs.put(LAST_TIME, System.currentTimeMillis().toString()); prefs.put(LAST_RESULT, result) }
    }


    fun pair(): PairState = pair(hub())

    fun adopt(hub: String, secret: String, name: String, hubApp: String?) = synchronized(lock) {
        if (hub != hub()) prefs.put(HUB, hub)
        prefs.put(HUB_APP, hubApp)
        prefs.put(SECRET, secret); prefs.put(PENDING_HUB, null); prefs.put(PENDING_SECRET, null)
        prefs.put(PAIRED, "true"); prefs.put(NAME, name); openStore().forgetShared(); knownSig = null
    }

    fun pair(address: String, syncAfter: Boolean = false): PairState = synchronized(lock) {
        val hub = address.trim()
        val switching = paired() && hub != hub()
        val state: PairState = try {
            val kept = if (switching) prefs.get(PENDING_SECRET)?.takeIf { prefs.get(PENDING_HUB) == hub } else prefs.get(SECRET)
            val secret = kept ?: ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            if (switching) { prefs.put(PENDING_HUB, hub); prefs.put(PENDING_SECRET, secret) }
            else { prefs.put(SECRET, secret); if (!paired() && hub != hub()) prefs.put(HUB, hub) }
            val a = post("http://$hub/pair", JSONObject().put("device", deviceName()).put("secret", secret).toString().toByteArray(), emptyMap())
            when (a.status) {
                200 -> JSONObject(String(a.body)).let { reply ->
                    val name = reply.optString("device", "kumapie")
                    adopt(hub, secret, name, reply.optString("app").ifEmpty { null })
                    PairState.Paired(name)
                }
                202 -> PairState.Waiting(code(secret))
                else -> PairState.Failed(String(a.body).ifBlank { "kumapie answered ${a.status}" })
            }
        } catch (e: Exception) {
            log("pair with $hub failed: $e")
            PairState.Failed("Can't reach kumapie at $hub (is \"answer other devices\" on in kumapie?): ${e.message ?: e}")
        }
        say((state as? PairState.Failed)?.why)
        if (syncAfter && state is PairState.Paired) sync()
        state
    }

    internal class Req(val body: ByteArray, val device: String, val events: JSONArray, val upload: JSONArray, val keyed: List<JSONObject>, val upto: Long?, val sent: JSONObject?, val keySet: Int, val cut: Long, val cardsSent: Map<String, Pair<Long, Long>> = emptyMap())

    private fun cardsRev(): Long = prefs.get(CARDS_REV)?.toLongOrNull()?.takeIf { prefs.get(CARDS_HUB) == hub() } ?: 0L

    internal fun buildRequest(store: Srs): Req {
        val dump = store.dump()
        val keys = HashMap<Long, String>()
        for (c in store.cards()) keyOf(c)?.let { keys[c.id] = it }
        val events = JSONArray()
        val rows = dump.getJSONArray("revlog")
        val mine = List(rows.length()) { rows.getJSONObject(it) }.sortedBy { it.getLong("id") }
        for (r in mine) keys[r.getLong("card")]?.let { k ->
            events.put(JSONObject().put("id", r.getLong("id")).put("key", k).put("time", r.getLong("time")).put("ease", r.getInt("rating")).put("device", r.optString("device")))
        }
        val device = deviceName()
        val (read, books) = places?.invoke() ?: (emptyMap<String, JSONObject>() to emptyMap())
        val keySet = keys.values.toSortedSet().hashCode()
        val since = prefs.get(SINCE)?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { it.optString("hub") == hub() && it.optInt("keys") == keySet }
        val keyed = List(events.length()) { events.getJSONObject(it) }
        val upto = since?.optLong("upto", 0L)?.takeIf { it > 0 && older(keyed, it) == since.optString("older") }
        val upload = if (upto == null) events else JSONArray().also { o -> for (i in 0 until events.length()) events.getJSONObject(i).takeIf { it.getLong("id") >= upto }?.let(o::put) }
        val cut = Srs.newId(System.currentTimeMillis() - UPLOAD_MARGIN_MS) / 1000 * 1000
        val cache = partsCache?.let { f -> partsMem?.takeIf { it.first == f }?.second ?: f.takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText(Charsets.UTF_8)) }.getOrNull() }?.also { partsMem = f to it } }
            ?.takeIf { it.optString("hub") == hub() }
        val epoch = since?.optString("epoch") ?: cache?.optString("epoch")
        val sent = cache?.takeIf { it.optString("epoch") == epoch }
        val cardsSent = LinkedHashMap<String, Pair<Long, Long>>()
        val cardsPart = media?.let {
            val up = JSONArray()
            for (c in store.outboxCards()) {
                if (cardsSent.size >= CARDS_UP) break
                val w = CardWire.of(c) ?: continue
                if (cardsSent.putIfAbsent(w.key, c.id to c.modified) == null) up.put(CardWire.json(w))
            }
            JSONObject().put("since", cardsRev()).put("up", up)
        }
        val body = JSONObject().put("format", FORMAT).put("device", device).put("person", "me").put("made", System.currentTimeMillis())
            .apply {
                if (epoch != null) put("since", DeltaSync.claim(epoch, since?.optLong("seq"), sent))
            }
            .put("app", app).put("caps", JSONArray(SyncProtocol.CAPS)).apply { label?.ifBlank { null }?.let { put("label", it) } }
            .put("events", upload).put("carded", own(device, keys.values)).apply { progress(store.myMarks(), device, read, books)?.let { put("progress", it) } }
            .apply { store.pendingShared()?.let { (t, w) -> put("known", JSONObject().put(Srs.LANG, JSONObject().put("time", t).put("words", JSONArray(w)))) } }
            .apply { cardsPart?.let { put("cards", it) } }
            .also(body)
            .toString().toByteArray(Charsets.UTF_8)
        return Req(body, device, events, upload, keyed, upto, sent, keySet, cut, cardsSent)
    }

    internal fun apply(store: Srs, answer: JSONObject, req: Req) {
        val device = req.device; val events = req.events; val upload = req.upload; val keyed = req.keyed; val sent = req.sent; val keySet = req.keySet; val cut = req.cut
        partsCache?.let { f -> fullParts(answer, sent, f) }
        prefs.put(HUB_APP, answer.optString("app").ifEmpty { null })
        answer.optJSONObject("fsrs")?.optJSONObject(Srs.LANG)?.let { store.useFsrs(it.optString("params").ifEmpty { null }, it.optString("retention").ifEmpty { null }) }
        answer.optJSONObject("carded")?.let { store.takeCarded(it, device) }
        answer.optJSONObject("cards")?.let { takeCards(store, it, req) }
        val theirs = answer.optJSONArray("events") ?: JSONArray()
        val incoming = List(theirs.length()) { theirs.getJSONObject(it) }
        val ours = byKey(store.cards().map { it.id to keyOf(it) })
        val take = pick(incoming, { it.optLong("id", -1) }, { it.optString("key") }, store.revlogIds(), ours)
        if (take.isNotEmpty()) store.take(take)
        if (answer.has("events") || answer.has("known")) {
            store.takeShared(answer.optJSONObject("known")?.optJSONObject(Srs.LANG)?.optLong("time") ?: 0, KnownWords.words(answer))
        }
        val sig = answer.optJSONObject("seq")?.takeIf { answer.has("parts") }?.let { q ->
            listOf(hub(), q.optString("epoch"), if (answer.optBoolean("partial")) -1L else q.optLong("top"), answer.optJSONObject("parts"), answer.optJSONObject("known")?.optJSONObject(Srs.LANG)?.optLong("time"),
                answer.optJSONObject("fsrs")?.optJSONObject(Srs.LANG), answer.has("known"), store.sharedTime(), store.myMarks().hashCode()).toString()
        }
        if ((answer.has("events") || answer.has("known")) && (sig == null || sig != knownSig)) {
            val known = KnownWords.of(answer, store.fsrs, store.sharedWords().takeIf { answer.has("known") })
            store.replaceKnown(known)
            store.replaceMarked(KnownWords.marks(answer.optJSONObject("progress"), store.myMarks()))
            log("known words from kumapie: ${known.size}")
            knownSig = sig
        }
        answer.optJSONObject("seq")?.let { prefs.put(SINCE, JSONObject().put("hub", hub()).put("epoch", it.optString("epoch")).put("seq", it.optLong("top")).put("keys", keySet)
            .apply { if (answer.optBoolean("partial")) put("upto", cut).put("older", older(keyed + take.map { it.first }, cut)) }.toString()) }
        say("ok: sent ${upload.length()}, took ${take.size}")
        log("sync with kumapie ok: sent ${upload.length()} of ${events.length()}, took ${take.size}")
    }

    @Volatile private var mediaWanted: Pair<List<String>, List<String>> = emptyList<String>() to emptyList()

    private fun takeCards(store: Srs, c: JSONObject, req: Req) {
        val ok = c.optJSONArray("ok")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
        store.sentCards(ok.mapNotNull { req.cardsSent[it] }.toMap())
        val down = c.optJSONArray("down") ?: JSONArray()
        val names = LinkedHashSet<String>()
        synchronized(store.mineLock) {
            for (i in 0 until down.length()) {
                val w = down.optJSONObject(i)?.let(CardWire::read) ?: continue
                store.putCard(w)
                names += CardWire.media(w.fields)
            }
        }
        prefs.put(CARDS_REV, c.optLong("rev").toString()); prefs.put(CARDS_HUB, hub())
        val need = c.optJSONArray("need")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty().filter(CardWire::safe)
        mediaWanted = need to names.filter { n -> media?.let { !java.io.File(it, n).isFile } == true }
        if (down.length() > 0 || ok.isNotEmpty()) log("cards: sent ${ok.size}, took ${down.length()}")
        if (c.optBoolean("more") || req.cardsSent.size >= CARDS_UP) more = true
    }

    @Volatile private var more = false

    private fun moveMedia(secret: String) {
        val dir = media ?: return
        val (up, down) = mediaWanted.also { mediaWanted = emptyList<String>() to emptyList() }
        val device = deviceName()
        for (n in up) {
            val f = java.io.File(dir, n).takeIf { it.isFile && it.length() <= kumahub.srs.hub.HubServer.MAX_BODY } ?: continue
            runCatching { open(hub(), "/media/put?n=$n", device, secret, f.readBytes()).run { try { check(responseCode == 200) { "put $n: $responseCode" } } finally { disconnect() } } }
                .onFailure { log("media up $n failed: $it") }
        }
        dir.mkdirs()
        for (n in down) runCatching {
            val u = open(hub(), "/media/get?n=$n", device, secret)
            try {
                if (u.responseCode != 200) return@runCatching
                val tmp = java.io.File(dir, ".$n.part")
                u.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                java.nio.file.Files.move(tmp.toPath(), java.io.File(dir, n).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } finally { u.disconnect() }
        }.onFailure { log("media down $n failed: $it") }
    }

    fun sync(): Boolean = synchronized(lock) {
        var rounds = 0
        var ok: Boolean
        do {
            more = false
            ok = syncOnce()
            if (ok) prefs.get(SECRET)?.let(::moveMedia)
        } while (ok && more && ++rounds < 50)
        ok
    }

    private fun syncOnce(): Boolean {
        if (!paired()) return false
        return try {
            val secret = prefs.get(SECRET) ?: return false
            val t0 = System.nanoTime()
            val store = openStore()
            val req = buildRequest(store)
            val t1 = System.nanoTime()
            val a = post("http://${hub()}/sync", req.body, mapOf("X-Device" to req.device, "X-Sig" to sign(secret, req.body)))
            val t2 = System.nanoTime()
            if (a.status == 403) {
                prefs.put(PAIRED, "false"); prefs.put(SECRET, null)
                say("kumapie no longer knows this device: pair again")
                return false
            }
            if (a.status != 200) error(String(a.body).ifBlank { "kumapie answered ${a.status}" })
            check(verify(secret, a.body, a.sig)) { "wrong signature from kumapie: pair again" }
            val answer = JSONObject(String(a.body))
            if (req.upto != null && !answer.optBoolean("partial")) { prefs.put(SINCE, null); return syncOnce() }
            apply(store, answer, req)
            answered(answer)
            val ms = { from: Long, to: Long -> (to - from) / 1_000_000 }
            log("sync timing: build ${ms(t0, t1)} ms, network ${ms(t1, t2)} ms, apply ${ms(t2, System.nanoTime())} ms, up ${req.body.size / 1024} KB, down ${a.body.size / 1024} KB")
            true
        } catch (e: Exception) {
            log("sync with kumapie failed: $e")
            say(if (e is java.net.ConnectException) {
                "kumapie is not answering: open kumapie once, or turn on its \"Also while kumapie is closed\" switch (sync settings). Trying again later"
            } else e.message ?: e.toString())
            false
        }
    }
}
