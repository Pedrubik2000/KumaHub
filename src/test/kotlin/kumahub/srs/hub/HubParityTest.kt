package kumahub.srs.hub

import kumahub.srs.JdbcSqlDb
import kumahub.srs.PeerPrefs
import kumahub.srs.PeerSync
import kumahub.srs.Srs
import kumahub.srs.SqlDb
import kumahub.srs.WordKey
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/** The hub against kumapie's own merge rules (DeviceFile.plan) and payload, and the pairing fixes of the sync plan. */
class HubParityTest {
    @TempDir lateinit var dir: File
    private val open = mutableListOf<SqlDb>()
    private val servers = mutableListOf<HubServer>()
    @AfterEach fun closeAll() { servers.forEach { it.stop() }; open.forEach { it.close() } }

    private fun store(titleOf: (String) -> String = { it }) = HubStore(File(dir, "s${System.nanoTime()}.json"), "hub", titleOf = titleOf)
    private fun file(device: String) = JSONObject().put("format", "kumapie-device-1").put("device", device).put("person", "me")
    private fun JSONArray.strings() = List(length()) { getString(it) }

    private fun hub(name: String = "hub.json", auto: Boolean = true): HubServer {
        lateinit var s: HubServer
        s = HubServer(HubStore(File(dir, name), "kumahon hub"), 0, InetAddress.getLoopbackAddress(), { d, _ -> if (auto) s.allow(d) }).also { it.start(); servers += it }
        return s
    }

    private fun post(hub: HubServer, path: String, body: ByteArray, headers: Map<String, String> = emptyMap()): Pair<Int, String> =
        (URL("http://127.0.0.1:${hub.localPort}$path").openConnection() as HttpURLConnection).run {
            requestMethod = "POST"; doOutput = true; setFixedLengthStreamingMode(body.size)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            outputStream.use { it.write(body) }
            val code = responseCode
            code to String((if (code < 400) inputStream else errorStream)?.readBytes() ?: ByteArray(0))
        }

    private fun pair(h: HubServer, device: String, secret: String) =
        post(h, "/pair", JSONObject().put("device", device).put("secret", secret).toString().toByteArray()).first

    private fun sync(h: HubServer, device: String, secret: String, body: JSONObject): Pair<Int, String> {
        val bytes = body.toString().toByteArray()
        return post(h, "/sync", bytes, mapOf("X-Device" to device, "X-Sig" to PeerSync.sign(secret, bytes)))
    }

    /** A /sync body with every key kumapie's DeviceFiles.payload writes (DeviceFile.kt:239-247), values as kumapie makes them. */
    private fun kumapiePayload(device: String) = file(device).put("model", "Pixel 8a").put("made", 1_000L)
        .put("progress", JSONObject()
            .put(device, JSONObject("""{"pos":{"ep1":[612.5,900]},"watch":{"2026-11-30":1200.5},"lang_watch":{"ja":{"2026-11-30":1200.5}},"lookups":{"猫":2},"gloss":{"猫":"cat"},"marked":{"犬":[true,800]},"ranges":{"ep1":[900,[[0,612.5]]]},"done":{"ep0":700},"unwatched":{"ep2":650}}"""))
            .put("Tab-S7", JSONObject("""{"pos":{"ep9":[10.0,500]},"watch":{},"marked":{}}"""))) // a third device's part, relayed
        .put("known", JSONObject().put("ja", JSONObject().put("time", 900L).put("words", JSONArray(listOf("猫", "犬")))))
        .put("personal", JSONArray().put(JSONObject().put("lang", "ja").put("text", "猫").put("target", "cat").put("reading", "ねこ").put("meaning", "cat").put("time", 950L).put("deleted", false)))
        .put("streams", JSONObject()
            .put("alone_last_Frieren", """{"at":990,"episode":"ep1"}""").put("alone_pos_Frieren", 612.5f).put("alone_len_Frieren", 1440.0f)
            .put("alone_seen", JSONArray(listOf("ep0", "ep1"))).put("alone_saved", """[{"id":"t1","title":"Frieren"}]""")
            .put("alone_marks", """{"ep1":[1,960]}""").put("alone_subs_big", true).put("alone_speed", "1.25"))
        .put("events", JSONArray().put(JSONObject().put("id", 5_000_123L).put("key", "ja|猫\tねこ").put("time", 5_000L).put("ease", 3).put("device", "Pixel 8a")))
        .put("carded", JSONObject().put(device, JSONObject().put("made", 999L).put("keys", JSONArray(listOf("ja|猫\tねこ"))).put("forms", JSONObject().put("ja|猫\tねこ", JSONArray(listOf("ネコ"))))))
        .put("fsrs", JSONObject().put("ja", JSONObject().put("params", "[0.2,1.2,3.1]").put("retention", """{"ja":0.88}""")))
        .put("media", JSONObject().put("files", 12).put("bytes", 345_678L))

    @Test fun aKumapiePayloadCrossesTheHubWithNothingLost() {
        val h = hub()
        assertEquals(200, pair(h, "Pixel-a1", "a".repeat(64)))
        assertEquals(200, pair(h, "Pixel-b2", "b".repeat(64)))
        val sent = kumapiePayload("Pixel-a1")
        assertEquals(200, sync(h, "Pixel-a1", "a".repeat(64), sent).first)
        // the other kumapie device gets all of it back
        val got = JSONObject(sync(h, "Pixel-b2", "b".repeat(64), file("Pixel-b2")).second)
        for (d in listOf("Pixel-a1", "Tab-S7")) assertTrue(got.getJSONObject("progress").getJSONObject(d).similar(sent.getJSONObject("progress").getJSONObject(d)), d)
        assertTrue(got.getJSONObject("known").similar(sent.getJSONObject("known")))
        assertTrue(got.getJSONArray("personal").similar(sent.getJSONArray("personal")))
        assertTrue(got.getJSONObject("streams").similar(sent.getJSONObject("streams")), got.getJSONObject("streams").toString())
        assertTrue(got.getJSONArray("events").similar(sent.getJSONArray("events")))
        assertTrue(got.getJSONObject("carded").similar(sent.getJSONObject("carded"))) // forms included
        assertTrue(got.getJSONObject("fsrs").similar(sent.getJSONObject("fsrs")))
        val dev = got.getJSONObject("devices").getJSONObject("Pixel-a1")
        assertEquals("Pixel 8a", dev.getString("model")); assertTrue(dev.getJSONObject("media").similar(sent.getJSONObject("media")))
        // and the file keeps it over a restart
        h.stop()
        val again = HubStore(File(dir, "hub.json"), "kumahon hub").merge(file("x"))
        assertTrue(again.getJSONObject("fsrs").similar(sent.getJSONObject("fsrs")))
        assertTrue(again.getJSONObject("streams").similar(sent.getJSONObject("streams")))
    }

    @Test fun notWatchedTravelsAndTheNewerMarkWins() {
        val s = store()
        fun streams(seen: List<String>, marks: String?) = JSONObject().put("alone_seen", JSONArray(seen)).apply { marks?.let { put("alone_marks", it) } }
        fun seen(o: JSONObject) = o.getJSONObject("streams").getJSONArray("alone_seen").strings().toSet()
        s.merge(file("A").put("streams", streams(listOf("e1", "e2"), null)))
        // A un-marks e2
        assertEquals(setOf("e1"), seen(s.merge(file("A").put("streams", streams(listOf("e1"), """{"e2":[0,10]}""")))))
        // an older kumapie on B still sends e2 as seen: the mark takes it out again
        assertEquals(setOf("e1"), seen(s.merge(file("B").put("streams", streams(listOf("e1", "e2"), null)))))
        // an older mark does not win; a newer "seen" mark brings it back
        assertEquals(setOf("e1"), seen(s.merge(file("B").put("streams", streams(emptyList(), """{"e2":[1,5]}""")))))
        val r = s.merge(file("B").put("streams", streams(emptyList(), """{"e2":[1,20]}""")))
        assertEquals(setOf("e1", "e2"), seen(r))
        assertEquals("""{"e2":[1,20]}""", r.getJSONObject("streams").getString("alone_marks"))
    }

    @Test fun theCleanFlagIsNeverTakenAndPlacesFollowTheTitleFunction() {
        val title = { k: String -> k.substringBefore('#') } // as Addons.titleOf maps a place key to its show
        for ((s, moved) in listOf(store(title) to true, store() to false)) {
            s.merge(file("A").put("streams", JSONObject().put("alone_last_T", """{"at":1}""").put("alone_pos_T#3", 5.0)))
            val r = s.merge(file("B").put("streams", JSONObject().put("alone_last_T", """{"at":2}""").put("alone_pos_T#3", 9.0).put("alone_off_clean", true)))
            val st = r.getJSONObject("streams")
            assertEquals(if (moved) 9.0 else 5.0, st.getDouble("alone_pos_T#3"))
            assertFalse(st.has("alone_off_clean"))
        }
    }

    @Test fun cardedWithoutMadeIsNotRefused() {
        val s = store()
        s.merge(file("A").put("carded", JSONObject().put("D", JSONObject().put("made", 5).put("keys", JSONArray(listOf("k1"))))))
        val r = s.merge(file("A").put("carded", JSONObject().put("D", JSONObject().put("keys", JSONArray(listOf("k2"))))))
        assertEquals(listOf("k1"), r.getJSONObject("carded").getJSONObject("D").getJSONArray("keys").strings()) // made 0 < 5
        // a hub for another person refuses "me", as kumapie does
        val other = HubStore(File(dir, "g.json"), "hub", person = "giovanna")
        assertEquals("giovanna", other.merge(file("A").put("person", "giovanna")).getString("person"))
        assertTrue(runCatching { other.merge(file("A")) }.isFailure)
    }

    @Test fun theHubsOwnDeviceSyncsLikeAnyPeer() {
        // kumahon's HubHost: hubName = its own device name, paired locally under that name, and its PeerSync syncs as that device
        val h = hub()
        val own = "kumahon hub"
        h.store.addPeer(own, "o".repeat(64))
        assertEquals(200, pair(h, "Pixel-b2", "b".repeat(64)))
        val sent = file(own).put("carded", JSONObject().put(own, JSONObject().put("made", 7).put("keys", JSONArray(listOf("ja|猫\tねこ")))))
            .put("progress", JSONObject().put(own, JSONObject("""{"pos":{},"watch":{},"lookups":{},"marked":{"猫":[true,70]}}""")))
        assertEquals(200, sync(h, own, "o".repeat(64), sent).first)
        val got = JSONObject(sync(h, "Pixel-b2", "b".repeat(64), file("Pixel-b2")).second)
        assertTrue(got.getJSONObject("carded").getJSONObject(own).similar(sent.getJSONObject("carded").getJSONObject(own)))
        assertTrue(got.getJSONObject("progress").getJSONObject(own).similar(sent.getJSONObject("progress").getJSONObject(own)))
    }

    @Test fun theHubKeepsTheOldSecretUntilTheNewOneSignsASync() {
        val h = hub()
        val (s1, s2) = "1".repeat(64) to "2".repeat(64)
        assertEquals(200, pair(h, "A", s1))
        assertEquals(200, pair(h, "A", s2)) // re-paired (allowed at once here): s2 waits beside s1
        assertEquals(listOf(s2, s1), h.store.secretsOf("A")); assertEquals(s1, h.store.secretOf("A"))
        assertEquals(200, sync(h, "A", s1, file("A")).first) // the client went back to s1 (cancel): still syncs
        assertEquals(200, sync(h, "A", s2, file("A")).first) // s2's first sync makes it the one
        assertEquals(listOf(s2), h.store.secretsOf("A"))
        assertEquals(403, sync(h, "A", s1, file("A")).first)
        assertEquals(listOf(s2), HubStore(File(dir, "hub.json"), "kumahon hub").secretsOf("A")) // saved
    }

    private class Device(val store: Srs, val prefs: MutableMap<String, String?>, val peer: PeerSync)

    private fun device(name: String, hub: HubServer): Device {
        val store = Srs(JdbcSqlDb(File(dir, "$name.db")).also { open += it }, name)
        val prefs = HashMap<String, String?>(mapOf(PeerSync.DEVICE_NAME to name, PeerSync.HUB to "127.0.0.1:${hub.localPort}"))
        return Device(store, prefs, PeerSync(object : PeerPrefs { override fun get(k: String) = prefs[k]; override fun put(k: String, v: String?) { prefs[k] = v } }, { store }, "m"))
    }

    @Test fun aSyncUploadsOnlyTheEventsFromTheLastCutWhileNoOlderOneAppeared() {
        val d = device("kumahon A", hub())
        val c = d.store.addCard(WordKey.furigana("猫", "ねこ"), "s", "m", null, null, null, JSONObject().put("Reading", "ねこ").toString())
        val now = System.currentTimeMillis()
        d.store.rate(c.id, 3, now = now - 86_400_000L)
        assertTrue(d.peer.pair() is PeerSync.PairState.Paired)
        assertTrue(d.peer.sync()); assertEquals("ok: sent 1, took 0", d.prefs[PeerSync.LAST_RESULT]) // first: everything (a full answer: no cut yet)
        assertTrue(d.peer.sync()); assertEquals("ok: sent 1, took 0", d.prefs[PeerSync.LAST_RESULT]) // partial answer: the cut is kept
        d.store.rate(c.id, 3, now = now - 60_000L)
        assertTrue(d.peer.sync()); assertEquals("ok: sent 1, took 0", d.prefs[PeerSync.LAST_RESULT]) // only the new one
        d.store.rate(c.id, 3, now = now - 7_200_000L) // an older event appeared (an import): everything again
        assertTrue(d.peer.sync()); assertEquals("ok: sent 3, took 0", d.prefs[PeerSync.LAST_RESULT])
        assertTrue(d.peer.sync()); assertEquals("ok: sent 1, took 0", d.prefs[PeerSync.LAST_RESULT]) // the one inside the margin
        // the hub lost our epoch (a reset kumapie): the cut upload gets a full answer, so the same sync sends everything
        d.prefs[PeerSync.SINCE] = JSONObject(d.prefs[PeerSync.SINCE]!!).put("epoch", "gone").toString()
        assertTrue(d.peer.sync()); assertEquals("ok: sent 3, took 0", d.prefs[PeerSync.LAST_RESULT])
    }
    @Test fun aSwitchToAnotherHubKeepsTheOldPairingUntilAllowedThenSyncsOnce() {
        val old = hub("old.json"); val new = hub("new.json", auto = false)
        val d = device("kumahon A", old)
        val c = d.store.addCard(WordKey.furigana("猫", "ねこ"), "s", "m", null, null, null, JSONObject().put("Reading", "ねこ").toString())
        d.store.rate(c.id, 3)
        assertTrue(d.peer.pair() is PeerSync.PairState.Paired)
        val (oldHub, oldSecret) = d.prefs[PeerSync.HUB] to d.prefs[PeerSync.SECRET]
        val there = "127.0.0.1:${new.localPort}"

        val w1 = d.peer.pair(there, syncAfter = true) as PeerSync.PairState.Waiting
        val w2 = d.peer.pair(there, syncAfter = true) as PeerSync.PairState.Waiting // asked again (after a cancel): same secret, no 409
        assertEquals(w1.code, w2.code)
        assertEquals(oldHub, d.prefs[PeerSync.HUB]); assertEquals(oldSecret, d.prefs[PeerSync.SECRET]); assertTrue(d.peer.paired())
        assertTrue(d.peer.sync(), d.peer.status()) // the standing pairing still works meanwhile
        assertEquals(0, new.store.eventCount())

        new.allow("kumahon A")
        assertEquals(PeerSync.PairState.Paired("kumahon hub"), d.peer.pair(there, syncAfter = true))
        assertEquals(there, d.prefs[PeerSync.HUB]); assertNull(d.prefs[PeerSync.PENDING_HUB]); assertNull(d.prefs[PeerSync.PENDING_SECRET])
        assertEquals(1, new.store.eventCount()) // synced once right after ALLOWED
    }
    @Test fun aSyncThatChangesNothingDoesNotRewriteTheStore() {
        val f = File(dir, "same.json")
        val h = HubStore(f, "hub")
        fun req(made: Long) = file("Tab").put("made", made).put("model", "SM-T970").put("label", "Tab")
            .put("events", JSONArray().put(JSONObject().put("id", 1L).put("key", "k").put("time", 5L).put("ease", 3).put("device", "Tab")))
            .put("progress", JSONObject().put("Tab", JSONObject().put("watch", JSONObject().put("x", JSONObject().put("pos", 1.0).put("at", 10L)))))
            .put("known", JSONObject().put("ja", JSONObject().put("time", 7L).put("words", JSONArray().put("猫"))))
            .put("fsrs", JSONObject().put("ja", JSONObject().put("params", "1,2")))
            .put("personal", JSONArray().put(JSONObject().put("lang", "ja").put("text", "猫").put("time", 5L)))
        val first = h.merge(req(100))
        f.setLastModified(1_000_000L)
        val again = h.merge(req(200)) // same content, only `made` moved
        assertEquals(1_000_000L, f.lastModified(), "nothing changed: the file is not written")
        assertEquals(first.getJSONObject("parts").toString(), again.getJSONObject("parts").toString(), "no part gets a new version")
        assertEquals(1, again.getJSONArray("events").length())
        h.merge(req(300).put("events", JSONArray().put(JSONObject().put("id", 2L).put("key", "k").put("time", 6L).put("ease", 1).put("device", "Tab"))))
        assertTrue(f.lastModified() != 1_000_000L, "a new event is written")
        assertEquals(2, HubStore(f, "hub").merge(file("x")).getJSONArray("events").length())
    }
    @Test fun reviewedFromAPartialAnswerIsCachedEvenWhenNoPartVersionMoved() {
        val d = device("kumahon A", hub())
        val cache = File(dir, "parts.json"); d.peer.partsCache = cache
        val c = d.store.addCard(WordKey.furigana("猫", "ねこ"), "s", "m", null, null, null, JSONObject().put("Reading", "ねこ").toString())
        d.store.rate(c.id, 3)
        assertTrue(d.peer.pair() is PeerSync.PairState.Paired)
        assertTrue(d.peer.sync()) // full answer: the cache has the versions but no reviewed
        assertTrue(d.peer.sync()) // partial: reviewed comes once, same versions
        assertTrue(JSONObject(cache.readText()).has("reviewed"), "kept, so the next sync claims it and the hub leaves it out")
    }
    @Test fun reviewedGetsANewVersionOnlyWhenItsKeysChange() {
        val h = HubStore(File(dir, "rev.json"), "hub")
        fun ev(id: Long, key: String, ease: Int) = JSONObject().put("id", id).put("key", key).put("time", id).put("ease", ease).put("device", "Tab")
        fun ver(events: JSONArray) = h.merge(file("Tab").put("events", events)).getJSONObject("parts").getLong("w:reviewed")
        val cat = "ja|猫	ねこ"; val dog = "ja|犬	いぬ"
        val v1 = ver(JSONArray().put(ev(1, cat, 3)))
        assertEquals(v1, ver(JSONArray().put(ev(2, cat, 4))), "a second rating of a reviewed card: same list, same version")
        val v2 = ver(JSONArray().put(ev(3, dog, 3)))
        assertTrue(v2 > v1, "a new reviewed key: a new version")
        assertTrue(ver(JSONArray().put(ev(4, dog, 0))) > v2, "an undo that takes the key out: a new version")
    }
    @Test fun aClientWithSinceGetsOnlyTheNewEventsAndTheSameKnownWords() {
        val f = File(dir, "since.json")
        var h = HubStore(f, "hub")
        fun ev(id: Long, key: String, ease: Int) = JSONObject().put("id", id).put("key", key).put("time", id).put("ease", ease).put("device", "Tab")
        val cat = "ja|猫	ねこ"; val dog = "ja|犬	いぬ"; val bird = "ja|鳥	とり"
        val first = h.merge(file("Tab").put("events", JSONArray().put(ev(1, cat, 3)).put(ev(2, dog, 3)).put(ev(3, dog, 0))))
        assertFalse(first.optBoolean("partial")); assertEquals(3, first.getJSONArray("events").length())
        val seq = first.getJSONObject("seq"); assertEquals(3, seq.getInt("top"))
        // a late event from a third device with an OLD revlog id still arrives after the client's seq
        h.merge(file("Pixel").put("events", JSONArray().put(ev(0, bird, 2))))
        val since = JSONObject().put("epoch", seq.getString("epoch")).put("seq", 3)
        val part = h.merge(file("Tab").put("since", since))
        assertTrue(part.getBoolean("partial"))
        assertEquals(listOf(0L), List(part.getJSONArray("events").length()) { part.getJSONArray("events").getJSONObject(it).getLong("id") })
        assertEquals(4, part.getJSONObject("seq").getInt("top"))
        val full = h.merge(file("Tab"))
        assertFalse(full.optBoolean("partial")); assertEquals(4, full.getJSONArray("events").length())
        assertEquals(kumahub.srs.KnownWords.of(full, kumahub.srs.Fsrs6()), kumahub.srs.KnownWords.of(part, kumahub.srs.Fsrs6())) // dog undone: not known
        // the epoch and the order survive a reload; a wrong epoch or a seq past the top = everything
        h = HubStore(f, "hub")
        assertEquals(0, h.merge(file("Tab").put("since", JSONObject().put("epoch", seq.getString("epoch")).put("seq", 4))).getJSONArray("events").length())
        assertEquals(4, h.merge(file("Tab").put("since", JSONObject().put("epoch", "other").put("seq", 4))).getJSONArray("events").length())
        assertEquals(4, h.merge(file("Tab").put("since", JSONObject().put("epoch", seq.getString("epoch")).put("seq", 99))).getJSONArray("events").length())
    }
    @Test fun aClientWithPartVersionsGetsOnlyTheChangedProgressAndCardedParts() {
        val f = File(dir, "parts.json")
        val h = HubStore(f, "hub")
        fun part(at: Long) = JSONObject().put("watch", JSONObject().put("x", JSONObject().put("pos", 1.0).put("at", at)))
        val a1 = h.merge(file("Tab").put("progress", JSONObject().put("Tab", part(10))).put("carded", JSONObject().put("Tab", JSONObject().put("made", 1L).put("keys", JSONArray().put("k")))))
        assertFalse(a1.optBoolean("parts_partial"))
        val have = a1.getJSONObject("parts"); val epoch = a1.getJSONObject("seq").getString("epoch")
        val a2 = h.merge(file("Pixel").put("progress", JSONObject().put("Pixel", part(20))).put("since", JSONObject().put("epoch", epoch).put("parts", have)))
        assertTrue(a2.getBoolean("parts_partial"))
        assertEquals(listOf("Pixel"), a2.getJSONObject("progress").keys().asSequence().toList())
        assertEquals(0, a2.getJSONObject("carded").length())
        assertFalse(a2.has("known") || a2.has("streams") || a2.has("personal"), "unchanged whole parts are left out")
        // another epoch, or no parts: everything
        assertEquals(2, h.merge(file("x").put("since", JSONObject().put("epoch", "other").put("parts", have))).getJSONObject("progress").length())
        // versions survive a reload: nothing new = nothing sent
        val a3 = HubStore(f, "hub").merge(file("x").put("since", JSONObject().put("epoch", epoch).put("parts", a2.getJSONObject("parts"))))
        assertEquals(0, a3.getJSONObject("progress").length())
        // a carded entry re-sent with only a newer made (every payload stamps it) is not a new version
        val a4 = h.merge(file("Tab").put("carded", JSONObject().put("Tab", JSONObject().put("made", 99L).put("keys", JSONArray().put("k"))))
            .put("since", JSONObject().put("epoch", epoch).put("parts", a2.getJSONObject("parts"))))
        assertEquals(0, a4.getJSONObject("carded").length())
    }
}
