package kumahub.srs.hub

import kumahub.srs.SyncProtocol
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.TreeMap

/**
 * The merged state of a kumapie sync hub, kept in one JSON file (kumapie's `DeviceFile.plan` rules, spec C:\dojo\work\kumahon\hub-spec.md):
 * events = union by id; progress = a part per device, the strictly newer one wins and is kept verbatim; known = the strictly newer time
 * per language; carded = the newer `made` per device; personal = the larger `time` per (lang, text); alone_* streams as kumapie
 * (incl. its seen marks, `alone_marks`, applied to `alone_seen`).
 * Paired peers (device -> secret) live in the same file. The hub keeps no cards, media or backups (the spec allows it).
 * It keeps the last `fsrs` per language a peer sent (no time in it: the last received, not the newest) (answered back, as a kumapie hub answers its own) and each peer's `model` and
 * `media` (answered as `devices`).
 * [hubName] is the answer's `device`: stable, and never the name of a kumapie device. [person] is the hub's person (kumapie: its owner).
 * [titleOf] maps a place key's rest (`alone_pos_<x>`) to its title, as kumapie's `Addons.titleOf`; the default is the rest as is.
 */
class HubStore(
    private val file: File,
    val hubName: String,
    private val titleOf: (String) -> String = { it },
    val person: String = "me",
    /** The hub's app ("kumahon", "kumapie", "hoshi"), answered as `app` (/pair and /sync); null = not sent (an old hub: clients send no cards). */
    val app: String? = null,
    private val log: (String) -> Unit = {}, // last: kumahon passes it as a trailing lambda
) {
    companion object {
        const val FORMAT = "kumapie-device-1"
        /** Answer parts sent whole, versioned as "w:<name>" (left out when the client already holds the current one). */
        val WHOLE = listOf("known", "personal", "streams", "reviewed")
        private const val LAST = "alone_last_"
        private const val SAVED = "alone_saved"
        private const val SEEN = "alone_seen"
        private const val DONE = "alone_off_clean" // kumapie's per-device flag: never taken from a peer
        private const val MARKS = "alone_marks" // kumapie's SeenMarks: {episode: [1|0, at]}, the newer mark per episode wins
    }

    private val peers = java.util.concurrent.ConcurrentHashMap<String, String>() // read without the merge lock (the UI asks)
    // A re-paired device's new secret, kept beside the old one until it signs a first /sync (pairing fix 3): a client that went back
    // to its old secret (it cancelled) still syncs.
    private val pending = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val events = TreeMap<Long, JSONObject>()
    // Event ids in the order this hub got them: an event's place here (1-based) is its arrival number, which a client's `since`
    // counts in. Revlog ids come from many devices, so "newer id" could miss a late event from a third device; arrival can't.
    private val arrival = ArrayList<Long>()
    // A new one whenever the store starts empty or unreadable: a client's `since` from another epoch is ignored (it gets everything).
    private var epoch = newEpoch()
    private var progress = JSONObject()
    private var known = JSONObject()
    private var carded = JSONObject()
    private var streams = JSONObject()
    private var fsrs = JSONObject()
    private var devices = JSONObject()
    private val personal = LinkedHashMap<Pair<String, String>, JSONObject>()
    // A version per progress part ("p:<device>") and carded entry ("c:<device>"), raised when that part changes: a client sending
    // the versions it holds (since.parts, same epoch) gets only the newer parts.
    private val partVer = HashMap<String, Long>()
    private var verTop = 0L

    init {
        if (file.isFile) try {
            val o = JSONObject(file.readText(Charsets.UTF_8))
            o.optJSONObject("peers")?.let { p -> p.keys().forEach { peers[it] = p.getString(it) } }
            o.optJSONObject("pending")?.let { p -> p.keys().forEach { pending[it] = p.getString(it) } }
            o.optJSONArray("events")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { events[it.getLong("id")] = it } }
            o.optJSONObject("progress")?.let { progress = it }
            o.optJSONObject("known")?.let { known = it }
            o.optJSONObject("carded")?.let { carded = it }
            o.optJSONObject("streams")?.let { streams = it }
            o.optJSONObject("fsrs")?.let { fsrs = it }
            o.optJSONObject("devices")?.let { devices = it }
            o.optJSONArray("personal")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { personal[it.getString("lang") to it.getString("text")] = it } }
            o.optString("epoch").ifEmpty { null }?.let { epoch = it }
            o.optJSONObject("partVer")?.let { v -> for (k in v.keys()) partVer[k] = v.getLong(k) }
            verTop = partVer.values.maxOrNull() ?: 0L
            for (k in progress.keys()) if ("p:$k" !in partVer) partVer["p:$k"] = ++verTop
            for (k in carded.keys()) if ("c:$k" !in partVer) partVer["c:$k"] = ++verTop
            val known = HashSet<Long>()
            o.optJSONArray("arrival")?.let { a -> for (i in 0 until a.length()) a.getLong(i).takeIf { it in events && known.add(it) }?.let { arrival += it } }
            events.keys.filter { it !in known }.let { if (it.isNotEmpty()) { arrival += it; if (o.has("arrival")) epoch = newEpoch() } } // a store from before arrival: by id order
        } catch (e: Exception) {
            // never overwrite what we could not read: set it aside, start empty
            peers.clear(); pending.clear(); events.clear(); personal.clear(); arrival.clear(); partVer.clear(); verTop = 0; epoch = newEpoch()
            progress = JSONObject(); known = JSONObject(); carded = JSONObject(); streams = JSONObject(); fsrs = JSONObject(); devices = JSONObject()
            val bad = File(file.absoluteFile.parentFile, file.name + ".bad-" + System.currentTimeMillis())
            val moved = runCatching { file.renameTo(bad) }.getOrDefault(false)
            log("hub: ${file.name} unreadable ($e); ${if (moved) "kept as ${bad.name}" else "COULD NOT be moved aside"}, starting empty")
        }
        for (w in WHOLE) if ("w:$w" !in partVer) partVer["w:$w"] = ++verTop // also for a new or reset store
    }

    /** The device's standing secret (null = not paired). */
    fun secretOf(device: String?): String? = device?.let { peers[it] }?.ifEmpty { null }

    /** Every secret the device may sign with: a new one waiting for its first /sync, then the standing one. */
    fun secretsOf(device: String?): List<String> =
        if (device == null) emptyList() else listOfNotNull(pending[device]?.ifEmpty { null }, secretOf(device)).distinct()

    /** Pairs [device] with [secret]. Already paired with another secret: the old one stays valid until the new one signs a /sync ([confirm]). */
    @Synchronized fun addPeer(device: String, secret: String) {
        if (secretOf(device).let { it == null || it == secret }) { peers[device] = secret; pending.remove(device) } else pending[device] = secret
        save()
    }

    /** [secret] just signed a /sync for [device]: if it was the waiting new one, it replaces the old. */
    @Synchronized fun confirm(device: String, secret: String) {
        if (pending[device] != secret) return
        peers[device] = secret; pending.remove(device); save()
    }

    @Synchronized fun eventCount(): Int = events.size

    /**
     * Merges one `/sync` request and answers with the whole merged state (the full event union). Throws on a bad file (the server
     * answers 422 with the message); nothing changes then, because every part is merged into copies and swapped in at the end.
     */
    @Synchronized fun merge(req: JSONObject, since: JSONObject? = req.optJSONObject("since")): JSONObject {
        require(req.optString("format") == FORMAT) { "Not a kumapie export file" }
        val from = req.getString("device")
        require(req.optString("person", person) == person) { "This file is ${req.optString("person")}'s and this hub is $person's: not merged." }

        val newProgress = copy(progress)
        req.optJSONObject("progress")?.let { t ->
            for (k in t.keys()) {
                val p = t.getJSONObject(k)
                if (newProgress.optJSONObject(k)?.let { newer(p, it) } != false) newProgress.put(k, p)
            }
        }
        val newKnown = copy(known)
        req.optJSONObject("known")?.let { t ->
            for (l in t.keys()) {
                val k = t.getJSONObject(l)
                if (k.getLong("time") > (newKnown.optJSONObject(l)?.optLong("time") ?: 0L)) {
                    newKnown.put(l, JSONObject().put("time", k.getLong("time")).put("words", k.optJSONArray("words") ?: JSONArray()))
                }
            }
        }
        val newCarded = copy(carded)
        req.optJSONObject("carded")?.let { t ->
            // kumapie's WordSync.carded: optLong (a missing made is 0, not a refused file). The hub's own name is NOT skipped (unlike kumapie: this hub keeps no local copy of its device's data).
            for (d in t.keys()) { val c = t.getJSONObject(d); if (c.optLong("made") > (newCarded.optJSONObject(d)?.optLong("made", -1) ?: -1L)) newCarded.put(d, c) }
        }
        val newPersonal = LinkedHashMap(personal)
        req.optJSONArray("personal")?.let { a ->
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val key = e.getString("lang") to e.getString("text")
                val old = newPersonal[key]
                // same time and same content = not a change (every kumapie payload re-sends its whole list)
                if (e.optLong("time") >= (old?.optLong("time") ?: Long.MIN_VALUE) && e.toString() != old?.toString()) newPersonal[key] = e
            }
        }
        val newStreams = streams(streams, req.optJSONObject("streams") ?: JSONObject())
        val newEvents = ArrayList<JSONObject>() // only the ones this hub doesn't have: an event never changes once made
        req.optJSONArray("events")?.let { a ->
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                // the four fields kumapie reads must exist: a half event is a 422, never stored
                val ev = JSONObject().put("id", e.getLong("id")).put("key", e.getString("key")).put("time", e.getLong("time"))
                    .put("ease", e.getInt("ease")).put("device", e.optString("device"))
                if (!events.containsKey(ev.getLong("id"))) newEvents.add(ev)
            }
        }
        // FSRS parameters per language: the LAST a peer sent, not the newest (kumapie's fsrs has no time; a kumapie device carries the PC-fitted ones).
        val newFsrs = copy(fsrs)
        req.optJSONObject("fsrs")?.let { t -> for (l in t.keys()) t.optJSONObject(l)?.takeIf { it.has("params") || it.has("retention") }?.takeIf { it.toString() != newFsrs.optJSONObject(l)?.toString() }?.let { newFsrs.put(l, it) } }
        val newDevices = copy(devices)
        if (listOf("model", "media", "app", "caps", "label").any(req::has)) // per device: what it is and what it understands (protocol 1, 5)
            newDevices.put(from, JSONObject().put("model", req.opt("model")).put("media", req.opt("media")).put("app", req.opt("app")).put("caps", req.opt("caps")).put("label", req.opt("label")).put("made", req.optLong("made")))
        val added = newEvents.distinctBy { it.getLong("id") }.size
        // Unchanged parts keep the very same objects (copy() is shallow, every rule only put()s a new value), so "changed" is a
        // reference check, not a serialisation. A device's `made` alone is not a reason to write the file.
        // every payload stamps its carded entry with made = now: only a change of the keys is a change (a new version, a file write)
        val cardedNew = newCarded.keys().asSequence().filter { newCarded.get(it) !== carded.opt(it) && bare(newCarded.optJSONObject(it)) != bare(carded.optJSONObject(it)) }.toList()
        val changed = added > 0 || !same(newProgress, progress) || !same(newKnown, known) || cardedNew.isNotEmpty() ||
            !same(newStreams, streams) || !same(newFsrs, fsrs) || newPersonal.any { (k, v) -> personal[k] !== v } ||
            devicesChanged(devices, newDevices)

        for (k in newProgress.keys()) if (newProgress.get(k) !== progress.opt(k)) partVer["p:$k"] = ++verTop
        for (k in cardedNew) partVer["c:$k"] = ++verTop
        if (!same(newKnown, known)) partVer["w:known"] = ++verTop
        if (!same(newStreams, streams)) partVer["w:streams"] = ++verTop
        if (newPersonal.size != personal.size || newPersonal.any { (k, v) -> personal[k] !== v }) partVer["w:personal"] = ++verTop
        progress = newProgress; known = newKnown; carded = newCarded; streams = newStreams; fsrs = newFsrs; devices = newDevices
        personal.clear(); personal.putAll(newPersonal)
        for (e in newEvents) if (events.put(e.getLong("id"), e) == null) { arrival += e.getLong("id"); reviewedCache = null }
        // a new version only when the set of reviewed keys changed: a rating of a card already reviewed leaves it (and clients keep theirs)
        if (added > 0) reviewedNow().let { now -> if (now.toString() != reviewedLast?.toString()) { partVer["w:reviewed"] = ++verTop; reviewedLast = now }; reviewedCache = now }
        // a store that couldn't be written may come back shorter: a new epoch, so no client trusts a seq from this one
        if (changed) try { save() } catch (e: Exception) { epoch = newEpoch(); throw e }
        return answer(added, since)
    }

    /**
     * [since] = the client's `{"epoch", "seq"}` from its last answer: same epoch = only the events that arrived after its seq, marked
     * `partial`, plus `reviewed` (every key with a standing rating, what KnownWords would replay from the full list). Anything else
     * (an old client, another hub, a reset store) = every event, as before. Every answer carries `seq` for the next time.
     */
    private fun answer(added: Int, since: JSONObject?) = JSONObject().put("format", FORMAT).put("device", hubName).put("person", person).put("made", System.currentTimeMillis())
        .apply {
            // progress + carded: with since.parts of this epoch, only the parts newer than the client's copy (parts_partial);
            // known / personal / streams / reviewed (WHOLE) the same way, left out whole when the client holds the current one
            val have = since?.takeIf { it.optString("epoch") == epoch }?.optJSONObject("parts")
            fun whole(name: String, value: () -> Any) { if (have == null || (partVer["w:$name"] ?: Long.MAX_VALUE) > have.optLong("w:$name", -1)) put(name, value()) }
            whole("known") { known }; whole("personal") { JSONArray(personal.values.toList()) }; whole("streams") { streams }
            fun newer(tag: String, all: JSONObject) = if (have == null) all else JSONObject().also { o ->
                for (k in all.keys()) if ((partVer["$tag:$k"] ?: Long.MAX_VALUE) > have.optLong("$tag:$k", -1)) o.put(k, all.get(k))
            }
            put("progress", newer("p", progress)); put("carded", newer("c", carded))
            if (have != null) put("parts_partial", true)
            put("parts", JSONObject(partVer as Map<*, *>))
            val from = since?.takeIf { it.optString("epoch") == epoch }?.optLong("seq", -1)?.takeIf { it in 0..arrival.size.toLong() }
            if (from == null) put("events", JSONArray(events.values.toList()))
            else { put("events", JSONArray(arrival.subList(from.toInt(), arrival.size).map { events.getValue(it) })).put("partial", true); whole("reviewed") { reviewed() } }
            put("seq", JSONObject().put("epoch", epoch).put("top", arrival.size))
        }
        .apply { if (fsrs.length() > 0) put("fsrs", fsrs); if (devices.length() > 0) put("devices", devices); app?.let { put("app", it) } }
        .put("caps", JSONArray(SyncProtocol.CAPS))
        .put("moved", JSONArray().put(JSONObject().put("what", "Review events").put("add", added).put("change", 0).put("keep", events.size - added)))

    private fun save() {
        val o = JSONObject().put("peers", JSONObject(peers as Map<*, *>)).put("pending", JSONObject(pending as Map<*, *>))
            .put("progress", progress).put("known", known).put("carded", carded).put("streams", streams).put("fsrs", fsrs).put("devices", devices)
            .put("personal", JSONArray(personal.values.toList())).put("events", JSONArray(events.values.toList()))
            .put("epoch", epoch).put("arrival", JSONArray(arrival)).put("partVer", JSONObject(partVer as Map<*, *>))
        file.absoluteFile.parentFile?.mkdirs()
        val tmp = File(file.absoluteFile.parentFile, file.name + ".tmp")
        tmp.writeText(o.toString(), Charsets.UTF_8)
        Files.move(tmp.toPath(), file.absoluteFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    // ---- kumapie's rules, ported (DeviceFile.kt streams / unmark / newer / age, SeenMarks) ----

    private fun streams(mine: JSONObject, theirs: JSONObject): JSONObject {
        val out = copy(mine)
        fun at(v: Any?) = (v as? String)?.let { runCatching { JSONObject(it).optLong("at") }.getOrNull() } ?: -1L
        val newer = theirs.keys().asSequence().filter { it.startsWith(LAST) && at(theirs.get(it)) > at(mine.opt(it)) }.toList()
        newer.forEach { out.put(it, theirs.getString(it)) }
        val titles = newer.map { it.removePrefix(LAST) }.toSet()
        for (k in theirs.keys()) {
            val v = theirs.get(k)
            when {
                k.startsWith(LAST) || k == DONE || k == MARKS -> Unit
                k == SAVED -> {
                    val had = objects(JSONArray((mine.opt(k) as? String) ?: "[]"))
                    val ids = had.map { it.optString("id") }.toSet()
                    val add = objects(JSONArray(v.toString())).filter { it.optString("id") !in ids }
                    if (add.isNotEmpty()) out.put(k, JSONArray(had + add).toString())
                }
                k == SEEN -> {
                    val had = strings(mine.opt(k) as? JSONArray).toSet()
                    val all = had + strings(v as? JSONArray)
                    if (all != had) out.put(k, JSONArray(all.toList()))
                }
                else -> {
                    val place = k.startsWith("alone_pos_") || k.startsWith("alone_len_")
                    if (!mine.has(k) || (place && titleOf(k.drop(10)) in titles && mine.get(k).toString() != v.toString())) out.put(k, v)
                }
            }
        }
        unmark(mine, theirs, out)
        return out
    }

    /** kumapie's `unmark`: "not watched" travels too. The newer mark per episode wins and is applied to the merged [SEEN] set. */
    private fun unmark(mine: JSONObject, theirs: JSONObject, out: JSONObject) {
        val had = marks(mine.optString(MARKS))
        val all = HashMap(had)
        for ((id, b) in marks(theirs.optString(MARKS))) {
            val a = all[id]
            if (a == null || b.second > a.second || (b.second == a.second && !b.first && a.first)) all[id] = b
        }
        if (all.isEmpty()) return
        if (all != had) out.put(MARKS, JSONObject().apply { all.toSortedMap().forEach { (id, m) -> put(id, JSONArray().put(if (m.first) 1 else 0).put(m.second)) } }.toString())
        val seen = strings(out.opt(SEEN) as? JSONArray).toSet()
        val now = seen + all.filterValues { it.first }.keys - all.filterValues { !it.first }.keys
        if (now != seen) out.put(SEEN, JSONArray(now.toList()))
    }

    private fun newEpoch() = java.util.UUID.randomUUID().toString()

    /** Keys with a standing rating after undos (ease 0 takes back the one before), as Srs.replay sees them: never null there. */
    private var reviewedCache: JSONArray? = null // rebuilt only when an event arrives
    private var reviewedLast: JSONArray? = null // the list w:reviewed's version stands for (this process; null = bump on the first change)

    private fun reviewed(): JSONArray = reviewedCache ?: reviewedNow().also { reviewedCache = it }

    private fun reviewedNow(): JSONArray {
        val standing = HashMap<String, Int>()
        for (e in events.values.sortedWith(compareBy({ it.optLong("time") }, { it.optLong("id") }))) {
            val k = e.optString("key")
            standing[k] = if (e.optInt("ease") == 0) maxOf(0, (standing[k] ?: 0) - 1) else (standing[k] ?: 0) + 1
        }
        return JSONArray(standing.filterValues { it > 0 }.keys.sorted())
    }

    /** A shallow copy: the values are shared, so the rules must only put() into it, never change a value in place. */
    private fun copy(o: JSONObject) = JSONObject().also { n -> for (k in o.keys()) n.put(k, o.get(k)) }

    private fun same(a: JSONObject, b: JSONObject) = a.length() == b.length() && a.keys().asSequence().all { a.get(it) === b.opt(it) }

    private fun bare(o: JSONObject?) = o?.let { JSONObject(it.toString()).apply { remove("made") }.toString() }

    private fun devicesChanged(old: JSONObject, new: JSONObject): Boolean {
        return old.length() != new.length() || new.keys().asSequence().any { new.get(it) !== old.opt(it) && bare(new.optJSONObject(it)) != bare(old.optJSONObject(it)) }
    }

    /** SeenMarks.read: {episode: [1|0, at]}; unreadable = none. */
    private fun marks(text: String): Map<String, Pair<Boolean, Long>> = runCatching {
        JSONObject(text.ifEmpty { "{}" }).let { o -> o.keys().asSequence().mapNotNull { id -> o.optJSONArray(id)?.let { id to Pair(it.optInt(0) == 1, it.optLong(1)) } }.toMap() }
    }.getOrDefault(emptyMap())

    private fun strings(a: JSONArray?) = if (a == null) emptyList() else List(a.length()) { a.getString(it) }

    private fun objects(a: JSONArray) = List(a.length()) { a.getJSONObject(it) }

    private fun newer(a: JSONObject, b: JSONObject) = age(a).let { x -> age(b).let { y -> x.first > y.first || (x.first == y.first && x.second > y.second) } }

    private fun age(p: JSONObject): Pair<Long, Double> {
        var t = 0L
        // every stamp in ms (kumapie's are seconds, read/books ms): mixed units would let any ms stamp beat a newer seconds one
        fun each(name: String, time: (Any) -> Long) { p.optJSONObject(name)?.let { o -> for (k in o.keys()) t = maxOf(t, runCatching { SyncProtocol.toMs(time(o.get(k))) }.getOrDefault(0)) } }
        each("pos") { (it as JSONArray).optLong(1) }
        each("marked") { (it as JSONArray).optLong(1) }
        each("ranges") { (it as JSONArray).optLong(0) }
        each("done") { (it as Number).toLong() }
        each("unwatched") { (it as Number).toLong() }
        each("read") { (it as JSONObject).optLong("at") } // a reading-only change makes the part newer too (protocol change 3)
        each("books") { (it as JSONObject).optLong("at") }
        val watch = p.optJSONObject("watch")?.let { o -> o.keys().asSequence().sumOf { o.optDouble(it, 0.0) } } ?: 0.0
        return t to watch
    }
}
