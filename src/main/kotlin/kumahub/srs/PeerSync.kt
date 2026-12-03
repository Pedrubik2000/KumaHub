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

/** The little key-value store the pairing lives in: SharedPreferences "kumahon_peer" on Android, a file on the desktop. Keys as in [PeerSync]; null = remove. */
interface PeerPrefs {
    fun get(k: String): String?
    fun put(k: String, v: String?)
}

/**
 * kumahon as one more peer of kumapie's device sync (its `DeviceSync`, port 47823): every device keeps its own cards, and what
 * crosses is the review history per word, as events matched by [WordKey]. We send every revlog row of our store as an event
 * (never card content, Pedro 2026-11-26) and take the answer's events for words we have a card for.
 * kumapie must have "answer other devices" on, and the user taps Allow once on its side ([pair]).
 *
 * [model] names this machine ("Pixel 8a"); [app] is sent as `app` ("kumahon", "hoshi"); [log] gets one line per sync or failed pairing.
 */
class PeerSync(
    private val prefs: PeerPrefs,
    private val openStore: () -> Srs,
    private val model: String,
    val app: String = SyncProtocol.KUMAHON,
    private val log: (String) -> Unit = {}, // last: the apps pass it as a trailing lambda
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
        /** A pairing asked of another hub while this one stands: its address and secret, kept until it answers 200. */
        const val PENDING_HUB = "pending_hub"
        const val PENDING_SECRET = "pending_secret"
        /** The standing hub's `app` from its last /pair 200 or /sync answer (absent = an old hub: another app). */
        const val HUB_APP = "hub_app"
        /** `{"hub", "epoch", "seq"}` of the last answer: sent as `since`, so the hub answers only the events after it (same hub only). */
        const val SINCE = "since"
        private const val FORMAT = "kumapie-device-1"
        private val lock = Any()

        // ---- pure parts (unit tested) ----

        /** The 4 digits the user sees on both devices: HMAC("pair") of the secret mod 10000. */
        fun code(secret: String, pub: String = ""): String = BigInteger(1, mac(secret, "pair".toByteArray() + pub.toByteArray())).mod(BigInteger.valueOf(10_000)).toString().padStart(4, '0')

        /** Lowercase hex HMAC-SHA256 of [body], the key being the secret's UTF-8 bytes. */
        fun sign(secret: String, body: ByteArray): String = mac(secret, body).joinToString("") { "%02x".format(it) }

        fun verify(secret: String, body: ByteArray, sig: String?): Boolean =
            sig != null && MessageDigest.isEqual(sign(secret, body).toByteArray(), sig.toByteArray())

        private fun mac(secret: String, data: ByteArray) =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256")) }.doFinal(data)

        /** Card key -> the lowest card id with it (kumapie's `toAdd` rule), from (card id, key or null). */
        fun byKey(cards: Collection<Pair<Long, String?>>): Map<String, Long> = HashMap<String, Long>().also { m ->
            for ((id, key) in cards.sortedBy { it.first }) if (key != null) m.putIfAbsent(key, id)
        }

        /** The incoming events to insert: those whose id we don't have and whose key is one of our cards, with that card. */
        fun <E> pick(events: List<E>, id: (E) -> Long, key: (E) -> String, have: Set<Long>, cards: Map<String, Long>): List<Pair<E, Long>> =
            events.filter { id(it) >= 0 && id(it) !in have }.mapNotNull { e -> cards[key(e)]?.let { e to it } }

        /** The key kumapie matches this card by (`ja|spelling<TAB>reading`, from its `word` field and the `Reading` field), or null. */
        fun keyOf(card: Srs.Card): String? =
            WordKey.cardKey(card.word, runCatching { JSONObject(card.fields).optString("Reading") }.getOrDefault(""))

        /**
         * This device's part of kumapie's `progress` (Progress.kt: a part per device, the hub keeps the newest): the marks, as
         * `marked[word] = [known, seconds]`, and the reading places [read] / [books] (itemKey -> place, see [SyncProtocol]); null when
         * all are empty.
         */
        fun progress(marks: Map<String, Pair<Boolean, Long>>, device: String, read: Map<String, JSONObject> = emptyMap(), books: Map<String, JSONObject> = emptyMap()): JSONObject? {
            if (marks.isEmpty() && read.isEmpty() && books.isEmpty()) return null
            val marked = JSONObject()
            for ((w, m) in marks) marked.put(w, JSONArray().put(m.first).put(m.second))
            val part = JSONObject().put("pos", JSONObject()).put("watch", JSONObject()).put("lookups", JSONObject()).put("marked", marked)
            if (read.isNotEmpty()) part.put("read", JSONObject(read))
            if (books.isNotEmpty()) part.put("books", JSONObject(books))
            return JSONObject().put(device, part)
        }

        /**
         * Our part of kumapie's `carded` (WordSync.own): {device: {made, keys}}, the whole sorted key list of our own cards each time (empty
         * when we have none, so a deleted last card clears on the hub: its merge takes the newer `made`). Never other devices' entries.
         */
        fun own(device: String, keys: Collection<String>, made: Long = System.currentTimeMillis()): JSONObject =
            JSONObject().put(device, JSONObject().put("made", made).put("keys", JSONArray(keys.distinct().sorted())))

        /** An upload's cut is this long before the sync: a review saved meanwhile is sent again next time (the hub keeps one per id). */
        const val UPLOAD_MARGIN_MS = 10 * 60_000L

        /** The revlog rows with an id below [cut] as "count:sum of ids": one appearing or going changes it. */
        fun older(rows: List<JSONObject>, cut: Long): String = rows.map { it.getLong("id") }.filter { it < cut }.let { "${it.size}:${it.sum()}" }

        /** The hub address is this device ("127.0.0.1:47823", "localhost"): kumapie runs here and its provider answers. */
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

    /** A `parts_partial` answer holds only the changed progress / carded parts: fill in the rest from [sent] (the cache we told the hub
     *  we have), so everything below sees full parts; then keep this answer's full parts + versions for the next sync. */
    private fun fullParts(answer: JSONObject, sent: JSONObject?, file: java.io.File) {
        if (answer.optBoolean("parts_partial") && sent != null) for (name in listOf("progress", "carded")) {
            val full = JSONObject(); val old = sent.optJSONObject(name) ?: JSONObject(); val new = answer.optJSONObject(name) ?: JSONObject()
            for (k in old.keys()) full.put(k, old.get(k))
            for (k in new.keys()) full.put(k, new.get(k))
            answer.put(name, full)
        }
        // whole parts the hub left out (unchanged): the cached ones
        // (reviewed belongs to partial events only: a full-events answer carries no reviewed, and its version must not adopt an old one)
        fun mine(w: String) = w != "reviewed" || answer.optBoolean("partial")
        if (answer.optBoolean("parts_partial") && sent != null) for (w in kumahub.srs.hub.HubStore.WHOLE) if (mine(w) && !answer.has(w) && sent.has(w)) answer.put(w, sent.get(w))
        val epoch = answer.optJSONObject("seq")?.optString("epoch") ?: return
        // nothing new, unless a whole part the cache lacks came (a full answer before left `reviewed` out: keep it now, or it comes every time)
        val lacked = kumahub.srs.hub.HubStore.WHOLE.any { w -> mine(w) && answer.has(w) && sent?.has(w) != true }
        if (sent != null && !lacked && epoch == sent.optString("epoch") && answer.optJSONObject("parts")?.toString() == sent.optJSONObject("parts")?.toString()) return
        val o = JSONObject().put("hub", hub()).put("epoch", epoch).put("parts", answer.optJSONObject("parts") ?: JSONObject())
            .put("progress", answer.optJSONObject("progress") ?: JSONObject()).put("carded", answer.optJSONObject("carded") ?: JSONObject())
            .apply { for (w in kumahub.srs.hub.HubStore.WHOLE) if (mine(w)) answer.opt(w)?.let { put(w, it) } }
        runCatching {
            file.absoluteFile.parentFile?.mkdirs()
            val tmp = java.io.File(file.absoluteFile.parentFile, file.name + ".tmp")
            tmp.writeText(o.toString(), Charsets.UTF_8)
            java.nio.file.Files.move(tmp.toPath(), file.absoluteFile.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }.onSuccess { partsMem = file to o }.onFailure { file.delete(); partsMem = null } // no cache = full parts next time, never a stale one
    }

    // ---- settings ----

    /** This install's name on kumapie ("kumahon Pixel 8a"): chosen once, then kept, so another kumahon never takes this one's pairing. */
    fun deviceName(): String {
        prefs.get(DEVICE_NAME)?.ifBlank { null }?.let { return it }
        // Already paired before this existed: kumapie knows us as "kumahon"; another name would be a 403 and a new pairing.
        val name = if (paired()) app else SyncProtocol.deviceName(app, model)
        prefs.put(DEVICE_NAME, name)
        return name
    }

    fun hub(): String = prefs.get(HUB)?.ifBlank { null } ?: DEFAULT_HUB

    /** This device's reading places for its progress part: manga (`read`) and novels (`books`), itemKey -> place ([SyncProtocol.readPlace] / [SyncProtocol.bookPlace]). Called once per [sync]. */
    @Volatile var places: (() -> Pair<Map<String, JSONObject>, Map<String, JSONObject>>)? = null

    /** The name people see for this device ("Galaxy Tab S7+", from Android's Settings.Global "device_name"); display only,
     *  never the pairing identity ([deviceName] stays). Null = not sent. */
    @Volatile var label: String? = null

    /** Where to keep the hub's last progress + carded parts (an app file); then the hub sends only the parts that changed. Null = full answers. */
    @Volatile var partsCache: java.io.File? = null
    @Volatile private var partsMem: Pair<java.io.File, JSONObject>? = null // the cache as last read or written: read the file once
    @Volatile private var knownSig: String? = null // what the known / marked lists were last built from (this process)

    /** The standing hub's app, as it last answered (null = it sent none). */
    fun hubApp(): String? = prefs.get(HUB_APP)?.ifBlank { null }

    /** Whether this client may send `cards` to the standing hub (only to a hub of its own app). */
    fun sendsCards(): Boolean = SyncProtocol.sendsCards(hubApp(), app)

    fun setHub(address: String) { prefs.put(HUB, address.trim()); prefs.put(HUB_APP, null) } // the next /pair or /sync answer says which app it is

    fun paired(): Boolean = prefs.get(PAIRED) == "true"

    /** When the last sync (or pairing) attempt ended, ms; 0 = never. */
    fun lastSyncTime(): Long = prefs.get(LAST_TIME)?.toLongOrNull() ?: 0L

    /** The settings line: what to do, or how the last sync went. */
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

    /** The last result line (null: forget it). */
    private fun say(result: String?) {
        if (result == null) { prefs.put(LAST_RESULT, null); prefs.put(LAST_TIME, null) }
        else { prefs.put(LAST_TIME, System.currentTimeMillis().toString()); prefs.put(LAST_RESULT, result) }
    }

    // ---- network ----

    /**
     * Asks kumapie to allow this device. The secret is made once and kept until paired (tapping again after Allow must send the same
     * one). 200 = allowed; 202 = waiting for the user's tap on kumapie (its pending list lives in memory: pair again if it restarted).
     * Blocking. Asks [hub], the standing hub: during a switch to another hub it stays the old one until the new one answers 200, so
     * the caller must poll the switch with `pair(address)`, never with this one.
     */
    fun pair(): PairState = pair(hub())

    /**
     * [pair] with the hub at [address] (pairing fixes 1, 2 and 4 of the sync plan). While paired with another hub, that pairing stays
     * as it is (hub, secret, name) until [address] answers 200: only then it is replaced, so a cancelled or refused switch loses nothing.
     * Every ask to the same address sends the same secret, so asking again after a cancel is not "two devices". [syncAfter]: one
     * [sync] right after a 200 (kumapie; kumahon's own screens sync themselves).
     */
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
                    prefs.put(HUB_APP, reply.optString("app").ifEmpty { null })
                    if (hub != hub()) prefs.put(HUB, hub)
                    prefs.put(SECRET, secret); prefs.put(PENDING_HUB, null); prefs.put(PENDING_SECRET, null)
                    prefs.put(PAIRED, "true"); prefs.put(NAME, name); openStore().forgetShared(); knownSig = null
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

    /**
     * One exchange with kumapie: our events and card keys out, its events in. Not paired = nothing done. One at a time. Never throws:
     * false (and the reason in [status]) on any failure; a 403 means kumapie forgot us: unpaired, [pair] again. Blocking.
     */
    fun sync(): Boolean = synchronized(lock) {
        if (!paired()) return false
        try {
            val secret = prefs.get(SECRET) ?: return false
            val store = openStore()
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
            // no "cards": card content never leaves kumahon, only rating events and card keys (Pedro 2026-11-26)
            val (read, books) = places?.invoke() ?: (emptyMap<String, JSONObject>() to emptyMap())
            // `pick` keeps only events for keys we have: a key new since then (a mined card, an edited reading) needs the earlier events
            // of other devices too, so a changed key set sends no since (one full answer)
            val keySet = keys.values.toSortedSet().hashCode()
            val since = prefs.get(SINCE)?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { it.optString("hub") == hub() && it.optInt("keys") == keySet }
            val keyed = List(events.length()) { events.getJSONObject(it) } // only rows with a key ever go to the hub
            // upload only the events from the last cut on while the hub holds every older one (kumapie's DeviceSince.eventsToSend):
            // same hub and keys (since), and no older event appeared or went here since (an import, a deleted card)
            val upto = since?.optLong("upto", 0L)?.takeIf { it > 0 && older(keyed, it) == since.optString("older") }
            val upload = if (upto == null) events else JSONArray().also { o -> for (i in 0 until events.length()) events.getJSONObject(i).takeIf { it.getLong("id") >= upto }?.let(o::put) }
            val cut = Srs.newId(System.currentTimeMillis() - UPLOAD_MARGIN_MS) / 1000 * 1000
            val cache = partsCache?.let { f -> partsMem?.takeIf { it.first == f }?.second ?: f.takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText(Charsets.UTF_8)) }.getOrNull() }?.also { partsMem = f to it } }
                ?.takeIf { it.optString("hub") == hub() }
            val epoch = since?.optString("epoch") ?: cache?.optString("epoch")
            val sent = cache?.takeIf { it.optString("epoch") == epoch }
            val body = JSONObject().put("format", FORMAT).put("device", device).put("person", "me").put("made", System.currentTimeMillis())
                .apply {
                    if (epoch != null) put("since", JSONObject().put("epoch", epoch).apply {
                        since?.let { put("seq", it.optLong("seq")) }
                        // claim a whole part's version only when the cache holds that part (an older cache may not)
                        sent?.optJSONObject("parts")?.let { p -> put("parts", JSONObject().also { o -> for (k in p.keys()) if (!k.startsWith("w:") || sent.has(k.removePrefix("w:"))) o.put(k, p.get(k)) }) }
                    })
                }
                .put("app", app).put("caps", JSONArray(SyncProtocol.CAPS)).apply { label?.ifBlank { null }?.let { put("label", it) } }
                .put("events", upload).put("carded", own(device, keys.values)).apply { progress(store.myMarks(), device, read, books)?.let { put("progress", it) } }
                .apply { store.pendingShared()?.let { (t, w) -> put("known", JSONObject().put(Srs.LANG, JSONObject().put("time", t).put("words", JSONArray(w)))) } }
                .toString().toByteArray(Charsets.UTF_8)
            val a = post("http://${hub()}/sync", body, mapOf("X-Device" to device, "X-Sig" to sign(secret, body)))
            if (a.status == 403) {
                prefs.put(PAIRED, "false"); prefs.put(SECRET, null)
                say("kumapie no longer knows this device: pair again")
                return false
            }
            if (a.status != 200) error(String(a.body).ifBlank { "kumapie answered ${a.status}" })
            check(verify(secret, a.body, a.sig)) { "wrong signature from kumapie: pair again" }
            val answer = JSONObject(String(a.body))
            // a cut upload answered in full: the hub lost our epoch (reset, another kumapie): send everything now, not one sync late
            if (upto != null && !answer.optBoolean("partial")) { prefs.put(SINCE, null); return sync() }
            partsCache?.let { f -> fullParts(answer, sent, f) }
            prefs.put(HUB_APP, answer.optString("app").ifEmpty { null })
            // kumapie's FSRS parameters, as its own devices take them (DeviceFiles.takeFsrs): same revlog, same schedule.
            answer.optJSONObject("fsrs")?.optJSONObject(Srs.LANG)?.let { store.useFsrs(it.optString("params").ifEmpty { null }, it.optString("retention").ifEmpty { null }) }
            answer.optJSONObject("carded")?.let { store.takeCarded(it, device) }
            val theirs = answer.optJSONArray("events") ?: JSONArray()
            val incoming = List(theirs.length()) { theirs.getJSONObject(it) }
            // Our cards and revlog may have changed while the request ran: read them again before inserting.
            val ours = byKey(store.cards().map { it.id to keyOf(it) })
            val take = pick(incoming, { it.optLong("id", -1) }, { it.optString("key") }, store.revlogIds(), ours)
            if (take.isNotEmpty()) store.take(take)
            // The words kumapie counts as known (an older kumapie without these keys: the list stays as it was).
            if (answer.has("events") || answer.has("known")) {
                // always: it also applies a local Jiten delta and refills a list forgotten by a new pairing
                store.takeShared(answer.optJSONObject("known")?.optJSONObject(Srs.LANG)?.optLong("time") ?: 0, KnownWords.words(answer))
            }
            // Rebuilding the known + marked lists costs ~0.3 s (18 k words): skip it when nothing they're built from changed since the
            // last time in this process: same hub epoch and event count, same part versions, known time, FSRS, shared list and own marks.
            val sig = answer.optJSONObject("seq")?.takeIf { answer.has("parts") }?.let { q ->
                // a partial answer's known words come from `reviewed` (its version is in parts), not the events: new events alone change nothing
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
            // only now: a sync that failed above must get the same events again next time
            answer.optJSONObject("seq")?.let { prefs.put(SINCE, JSONObject().put("hub", hub()).put("epoch", it.optString("epoch")).put("seq", it.optLong("top")).put("keys", keySet)
                // a cut only after a partial answer: the hub took our epoch, so it is the store that holds what we sent (a reset hub = all again)
                .apply { if (answer.optBoolean("partial")) put("upto", cut).put("older", older(keyed + take.map { it.first }, cut)) }.toString()) }
            say("ok: sent ${upload.length()}, took ${take.size}")
            log("sync with kumapie ok: sent ${upload.length()} of ${events.length()}, took ${take.size}")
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
