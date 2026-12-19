package kumahub.srs.hub

import kumahub.srs.DeltaSync
import kumahub.srs.SyncProtocol
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.TreeMap

class HubStore(
    private val file: File,
    val hubName: String,
    private val titleOf: (String) -> String = { it },
    val person: String = "me",
    val app: String? = null,
    private val log: (String) -> Unit = {},
) {
    companion object {
        const val FORMAT = "kumapie-device-1"
        private const val LAST = "alone_last_"
        private const val SAVED = "alone_saved"
        private const val SEEN = "alone_seen"
        private const val DONE = "alone_off_clean"
        private const val MARKS = "alone_marks"
        const val PENDING_MS = 24 * 60 * 60 * 1000L
    }

    private val peers = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val pending = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val pendingAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val addresses = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val nearbyNames = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val events = TreeMap<Long, JSONObject>()
    private val arrival = ArrayList<Long>()
    private var epoch = newEpoch()
    private var progress = JSONObject()
    private var known = JSONObject()
    private var carded = JSONObject()
    private var streams = JSONObject()
    private var settings = JSONObject()
    private var fsrs = JSONObject()
    private var devices = JSONObject()
    private val personal = LinkedHashMap<Pair<String, String>, JSONObject>()
    private val partVer = HashMap<String, Long>()
    private var verTop = 0L

    init {
        if (file.isFile) try {
            val o = JSONObject(file.readText(Charsets.UTF_8))
            o.optJSONObject("peers")?.let { p -> p.keys().forEach { peers[it] = p.getString(it) } }
            o.optJSONObject("pending")?.let { p -> p.keys().forEach { pending[it] = p.getString(it) } }
            o.optJSONObject("pendingAt")?.let { p -> p.keys().forEach { pendingAt[it] = p.getLong(it) } }
            for (d in pending.keys) pendingAt.putIfAbsent(d, System.currentTimeMillis())
            o.optJSONObject("addresses")?.let { p -> p.keys().forEach { addresses[it] = p.getString(it) } }
            o.optJSONObject("nearbyNames")?.let { p -> p.keys().forEach { nearbyNames[it] = p.getString(it) } }
            o.optJSONArray("events")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { events[it.getLong("id")] = it } }
            o.optJSONObject("progress")?.let { progress = it }
            o.optJSONObject("known")?.let { known = it }
            o.optJSONObject("carded")?.let { carded = it }
            o.optJSONObject("streams")?.let { streams = it }
            o.optJSONObject("settings")?.let { settings = it }
            o.optJSONObject("fsrs")?.let { fsrs = it }
            o.optJSONObject("devices")?.let { devices = it }
            o.optJSONArray("personal")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { personal[it.getString("lang") to it.getString("text")] = it } }
            o.optString("epoch").ifEmpty { null }?.let { epoch = it }
            o.optJSONObject("partVer")?.let { v -> for (k in v.keys()) partVer[k] = v.getLong(k) }
            verTop = partVer.values.maxOrNull() ?: 0L
            for (k in progress.keys()) if ("${DeltaSync.PROGRESS}:$k" !in partVer) partVer["${DeltaSync.PROGRESS}:$k"] = ++verTop
            for (k in carded.keys()) if ("${DeltaSync.CARDED}:$k" !in partVer) partVer["${DeltaSync.CARDED}:$k"] = ++verTop
            val known = HashSet<Long>()
            o.optJSONArray("arrival")?.let { a -> for (i in 0 until a.length()) a.getLong(i).takeIf { it in events && known.add(it) }?.let { arrival += it } }
            events.keys.filter { it !in known }.let { if (it.isNotEmpty()) { arrival += it; if (o.has("arrival")) epoch = newEpoch() } }
        } catch (e: Exception) {
            peers.clear(); pending.clear(); pendingAt.clear(); addresses.clear(); nearbyNames.clear(); events.clear(); personal.clear(); arrival.clear(); partVer.clear(); verTop = 0; epoch = newEpoch()
            progress = JSONObject(); known = JSONObject(); carded = JSONObject(); streams = JSONObject(); settings = JSONObject(); fsrs = JSONObject(); devices = JSONObject()
            val bad = File(file.absoluteFile.parentFile, file.name + ".bad-" + System.currentTimeMillis())
            val moved = runCatching { file.renameTo(bad) }.getOrDefault(false)
            log("hub: ${file.name} unreadable ($e); ${if (moved) "kept as ${bad.name}" else "COULD NOT be moved aside"}, starting empty")
        }
        for (w in DeltaSync.WHOLE) if (DeltaSync.wholeTag(w) !in partVer) partVer[DeltaSync.wholeTag(w)] = ++verTop
    }

    fun secretOf(device: String?): String? = device?.let { peers[it] }?.ifEmpty { null }

    fun secretsOf(device: String?): List<String> =
        if (device == null) emptyList() else listOfNotNull(pending[device]?.ifEmpty { null }?.takeIf { live(device) }, secretOf(device)).distinct()

    @Synchronized fun addPeer(device: String, secret: String) {
        if (secretOf(device).let { it == null || it == secret }) { peers[device] = secret; pending.remove(device); pendingAt.remove(device) } else { pending[device] = secret; pendingAt[device] = System.currentTimeMillis() }
        save()
    }

    @Synchronized fun removePeer(device: String) { peers.remove(device); pending.remove(device); pendingAt.remove(device); addresses.remove(device); nearbyNames.remove(device); save() }

    @Synchronized fun setNearbyName(device: String, name: String) {
        if (peers.containsKey(device) && nearbyNames.put(device, name) != name) save()
    }

    fun nearbyNames(): Map<String, String> = nearbyNames.filterKeys { peers.containsKey(it) }

    @Synchronized fun seen(device: String, address: String) {
        if (address.isEmpty() || device !in peers() || addresses.put(device, address) == address) return
        save()
    }

    fun addressOf(device: String): String? = addresses[device]

    fun peers(): Set<String> = peers.keys + pending.keys.filter(::live)

    private fun live(device: String) = (pendingAt[device] ?: 0L) > System.currentTimeMillis() - PENDING_MS

    @Synchronized fun confirm(device: String, secret: String) {
        if (pending[device] != secret || !live(device)) return
        peers[device] = secret; pending.remove(device); pendingAt.remove(device); save()
    }

    @Synchronized fun eventCount(): Int = events.size

    @Synchronized fun merge(req: JSONObject, since: JSONObject? = req.optJSONObject("since")): JSONObject {
        require(req.optString("format") == FORMAT) { "Not a kumapie export file" }
        val from = req.getString("device")
        require(req.optString("person", person) == person) { "This file is ${req.optString("person")}'s and this hub is $person's: not merged." }

        val progressTags = LinkedHashSet<String>(); val cardedTags = LinkedHashSet<String>(); val knownTags = LinkedHashSet<String>()
        val streamsTags = LinkedHashSet<String>(); val personalTags = LinkedHashSet<String>()
        val newProgress = copy(progress)
        req.optJSONObject("progress")?.let { t ->
            for (k in t.keys()) {
                val p = t.getJSONObject(k)
                if (newProgress.optJSONObject(k)?.let { newer(p, it) } != false) { newProgress.put(k, p); progressTags += "${DeltaSync.PROGRESS}:$k" }
            }
        }
        val newKnown = copy(known)
        req.optJSONObject("known")?.let { t ->
            for (l in t.keys()) {
                val k = t.getJSONObject(l)
                if (k.getLong("time") > (newKnown.optJSONObject(l)?.optLong("time") ?: 0L)) {
                    newKnown.put(l, JSONObject().put("time", k.getLong("time")).put("words", k.optJSONArray("words") ?: JSONArray()))
                    knownTags += DeltaSync.wholeTag("known")
                }
            }
        }
        val newCarded = copy(carded)
        req.optJSONObject("carded")?.let { t ->
            for (d in t.keys()) {
                val c = t.getJSONObject(d); val old = newCarded.optJSONObject(d)
                if (c.optLong("made") > (old?.optLong("made", -1) ?: -1L)) { newCarded.put(d, c); if (bare(c) != bare(old)) cardedTags += "${DeltaSync.CARDED}:$d" }
            }
        }
        val newPersonal = LinkedHashMap(personal)
        req.optJSONArray("personal")?.let { a ->
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val key = e.getString("lang") to e.getString("text")
                val old = newPersonal[key]
                if (e.optLong("time") >= (old?.optLong("time") ?: Long.MIN_VALUE) && e.toString() != old?.toString()) { newPersonal[key] = e; personalTags += DeltaSync.wholeTag("personal") }
            }
        }
        val newStreams = streams(streams, req.optJSONObject("streams") ?: JSONObject()).also { if (it.second) streamsTags += DeltaSync.wholeTag("streams") }.first
        val newSettings = settings(settings, req.optJSONObject("settings") ?: JSONObject()).also { if (it.second) streamsTags += DeltaSync.wholeTag("settings") }.first
        val newEvents = ArrayList<JSONObject>()
        req.optJSONArray("events")?.let { a ->
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val ev = JSONObject().put("id", e.getLong("id")).put("key", e.getString("key")).put("time", e.getLong("time"))
                    .put("ease", e.getInt("ease")).put("device", e.optString("device"))
                if (!events.containsKey(ev.getLong("id"))) newEvents.add(ev)
            }
        }
        val newFsrs = copy(fsrs); var fsrsChanged = false
        req.optJSONObject("fsrs")?.let { t -> for (l in t.keys()) t.optJSONObject(l)?.takeIf { it.has("params") || it.has("retention") }?.takeIf { it.toString() != newFsrs.optJSONObject(l)?.toString() }?.let { newFsrs.put(l, it); fsrsChanged = true } }
        val newDevices = copy(devices); var devicesChanged = false
        if (listOf("model", "media", "app", "caps", "label").any(req::has)) {
            val d = JSONObject().put("model", req.opt("model")).put("media", req.opt("media")).put("app", req.opt("app")).put("caps", req.opt("caps")).put("label", req.opt("label")).put("made", req.optLong("made"))
            devicesChanged = bare(d) != bare(devices.optJSONObject(from))
            newDevices.put(from, d)
        }
        val added = newEvents.distinctBy { it.getLong("id") }.size
        val changed = added > 0 || fsrsChanged || devicesChanged || listOf(progressTags, cardedTags, knownTags, streamsTags, personalTags).any { it.isNotEmpty() }
        for (t in progressTags + cardedTags + knownTags + streamsTags + personalTags) partVer[t] = ++verTop
        progress = newProgress; known = newKnown; carded = newCarded; streams = newStreams; settings = newSettings; fsrs = newFsrs; devices = newDevices
        personal.clear(); personal.putAll(newPersonal)
        for (e in newEvents) if (events.put(e.getLong("id"), e) == null) { arrival += e.getLong("id"); reviewedCache = null }
        if (added > 0) reviewedNow().let { now -> if (now.toString() != reviewedLast?.toString()) { partVer[DeltaSync.wholeTag(DeltaSync.REVIEWED)] = ++verTop; reviewedLast = now }; reviewedCache = now }
        if (changed) try { save() } catch (e: Exception) { epoch = newEpoch(); throw e }
        return answer(added, since)
    }

    private fun answer(added: Int, since: JSONObject?) = JSONObject().put("format", FORMAT).put("device", hubName).put("person", person).put("made", System.currentTimeMillis())
        .apply {
            DeltaSync.select(this, since, epoch, partVer, arrival.size,
                part = { when (it) { "known" -> known; "personal" -> JSONArray(personal.values.toList()); "streams" -> streams; "settings" -> settings; else -> reviewed() } },
                keyed = { if (it == "progress") progress else carded },
                events = { from -> JSONArray(if (from == null) events.values.toList() else arrival.subList(from, arrival.size).map { events.getValue(it) }) })
            put("seq", JSONObject().put("epoch", epoch).put("top", arrival.size))
        }
        .apply { if (fsrs.length() > 0) put("fsrs", fsrs); if (devices.length() > 0) put("devices", devices); app?.let { put("app", it) } }
        .put("caps", JSONArray(SyncProtocol.CAPS))
        .put("moved", JSONArray().put(JSONObject().put("what", "Review events").put("add", added).put("change", 0).put("keep", events.size - added)))

    private fun save() {
        pending.keys.filterNot(::live).forEach { pending.remove(it); pendingAt.remove(it) }
        val o = JSONObject().put("peers", JSONObject(peers as Map<*, *>)).put("pending", JSONObject(pending as Map<*, *>)).put("pendingAt", JSONObject(pendingAt as Map<*, *>)).put("addresses", JSONObject(addresses as Map<*, *>))
            .put("nearbyNames", JSONObject(nearbyNames as Map<*, *>))
            .put("progress", progress).put("known", known).put("carded", carded).put("streams", streams).put("settings", settings).put("fsrs", fsrs).put("devices", devices)
            .put("personal", JSONArray(personal.values.toList())).put("events", JSONArray(events.values.toList()))
            .put("epoch", epoch).put("arrival", JSONArray(arrival)).put("partVer", JSONObject(partVer as Map<*, *>))
        file.absoluteFile.parentFile?.mkdirs()
        val tmp = File(file.absoluteFile.parentFile, file.name + ".tmp")
        tmp.writeText(o.toString(), Charsets.UTF_8)
        Files.move(tmp.toPath(), file.absoluteFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }


    private fun settings(mine: JSONObject, theirs: JSONObject): Pair<JSONObject, Boolean> {
        val out = copy(mine); var dirty = false
        fun filled(o: JSONObject) = when (val v = o.opt("v")) { null, JSONObject.NULL, "" -> false; is JSONArray -> v.length() > 0; is JSONObject -> v.length() > 0; else -> true }
        for (k in theirs.keys()) {
            val b = theirs.optJSONObject(k)?.takeIf { it.has("v") && it.opt("t") is Number } ?: continue
            val a = out.optJSONObject(k)
            val t = b.getLong("t"); val by = b.optString("by")
            if (a == null || t > a.optLong("t") || (t == a.optLong("t") && t != 0L && compareValuesBy(b, a, ::filled, { it.optString("by") }) > 0)) {
                out.put(k, JSONObject().put("v", b.get("v")).put("t", t).put("by", by)); dirty = true
            }
        }
        return out to dirty
    }

    private fun streams(mine: JSONObject, theirs: JSONObject): Pair<JSONObject, Boolean> {
        val out = copy(mine); var dirty = false
        fun put(k: String, v: Any) { out.put(k, v); dirty = true }
        fun at(v: Any?) = (v as? String)?.let { runCatching { JSONObject(it).optLong("at") }.getOrNull() } ?: -1L
        val newer = theirs.keys().asSequence().filter { it.startsWith(LAST) && at(theirs.get(it)) > at(mine.opt(it)) }.toList()
        newer.forEach { put(it, theirs.getString(it)) }
        val titles = newer.map { it.removePrefix(LAST) }.toSet()
        for (k in theirs.keys()) {
            val v = theirs.get(k)
            when {
                k.startsWith(LAST) || k == DONE || k == MARKS -> Unit
                k == SAVED -> {
                    val had = objects(JSONArray((mine.opt(k) as? String) ?: "[]"))
                    val ids = had.map { it.optString("id") }.toSet()
                    val add = objects(JSONArray(v.toString())).filter { it.optString("id") !in ids }
                    if (add.isNotEmpty()) put(k, JSONArray(had + add).toString())
                }
                k == SEEN -> {
                    val had = strings(mine.opt(k) as? JSONArray).toSet()
                    val all = had + strings(v as? JSONArray)
                    if (all != had) put(k, JSONArray(all.toList()))
                }
                else -> {
                    val place = k.startsWith("alone_pos_") || k.startsWith("alone_len_")
                    if (!mine.has(k) || (place && titleOf(k.drop(10)) in titles && mine.get(k).toString() != v.toString())) put(k, v)
                }
            }
        }
        return out to (unmark(mine, theirs, out) || dirty)
    }

    private fun unmark(mine: JSONObject, theirs: JSONObject, out: JSONObject): Boolean {
        var dirty = false
        val had = marks(mine.optString(MARKS))
        val all = HashMap(had)
        for ((id, b) in marks(theirs.optString(MARKS))) {
            val a = all[id]
            if (a == null || b.second > a.second || (b.second == a.second && !b.first && a.first)) all[id] = b
        }
        if (all.isEmpty()) return false
        if (all != had) { dirty = true; out.put(MARKS, JSONObject().apply { all.toSortedMap().forEach { (id, m) -> put(id, JSONArray().put(if (m.first) 1 else 0).put(m.second)) } }.toString()) }
        val seen = strings(out.opt(SEEN) as? JSONArray).toSet()
        val now = seen + all.filterValues { it.first }.keys - all.filterValues { !it.first }.keys
        if (now != seen) { out.put(SEEN, JSONArray(now.toList())); dirty = true }
        return dirty
    }

    private fun newEpoch() = java.util.UUID.randomUUID().toString()

    private var reviewedCache: JSONArray? = null
    private var reviewedLast: JSONArray? = null

    private fun reviewed(): JSONArray = reviewedCache ?: reviewedNow().also { reviewedCache = it }

    private fun reviewedNow(): JSONArray {
        val standing = HashMap<String, Int>()
        for (e in events.values.sortedWith(compareBy({ it.optLong("time") }, { it.optLong("id") }))) {
            val k = e.optString("key")
            standing[k] = if (e.optInt("ease") == 0) maxOf(0, (standing[k] ?: 0) - 1) else (standing[k] ?: 0) + 1
        }
        return JSONArray(standing.filterValues { it > 0 }.keys.sorted())
    }

    private fun copy(o: JSONObject) = JSONObject().also { n -> for (k in o.keys()) n.put(k, o.get(k)) }

    private fun bare(o: JSONObject?) = o?.let { JSONObject(it.toString()).apply { remove("made") }.toString() }

    private fun marks(text: String): Map<String, Pair<Boolean, Long>> = runCatching {
        JSONObject(text.ifEmpty { "{}" }).let { o -> o.keys().asSequence().mapNotNull { id -> o.optJSONArray(id)?.let { id to Pair(it.optInt(0) == 1, it.optLong(1)) } }.toMap() }
    }.getOrDefault(emptyMap())

    private fun strings(a: JSONArray?) = if (a == null) emptyList() else List(a.length()) { a.getString(it) }

    private fun objects(a: JSONArray) = List(a.length()) { a.getJSONObject(it) }

    private fun newer(a: JSONObject, b: JSONObject) = age(a).let { x -> age(b).let { y -> x.first > y.first || (x.first == y.first && x.second > y.second) } }

    private fun age(p: JSONObject): Pair<Long, Double> {
        var t = 0L
        fun each(name: String, time: (Any) -> Long) { p.optJSONObject(name)?.let { o -> for (k in o.keys()) t = maxOf(t, runCatching { SyncProtocol.toMs(time(o.get(k))) }.getOrDefault(0)) } }
        each("pos") { (it as JSONArray).optLong(1) }
        each("marked") { (it as JSONArray).optLong(1) }
        each("ranges") { (it as JSONArray).optLong(0) }
        each("done") { (it as Number).toLong() }
        each("unwatched") { (it as Number).toLong() }
        each("read") { (it as JSONObject).optLong("at") }
        each("books") { (it as JSONObject).optLong("at") }
        t = maxOf(t, kumahub.stats.ReadingSessions.latest(p))
        val watch = p.optJSONObject("watch")?.let { o -> o.keys().asSequence().sumOf { o.optDouble(it, 0.0) } } ?: 0.0
        return t to watch
    }
}
