package kumahub.srs.hub

import kumahub.srs.JdbcSqlDb
import kumahub.srs.PeerSync
import kumahub.srs.SqlDb
import kumahub.srs.Srs
import kumahub.srs.WordKey
import kumahub.srs.asPrefs
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress

class CardSyncTest {
    @TempDir lateinit var dir: File
    private val open = mutableListOf<SqlDb>()
    private val servers = mutableListOf<HubServer>()
    @AfterEach fun closeAll() { servers.forEach { it.stop() }; open.forEach { it.close() } }

    private fun store(name: String) = Srs(JdbcSqlDb(File(dir, "$name.db")).also { open += it }, name)

    private class Device(val name: String, val store: Srs, val media: File, val peer: PeerSync)

    private fun device(name: String, hub: HubServer): Device {
        val store = store(name)
        val media = File(dir, "$name-media").apply { mkdirs() }
        val prefs = HashMap<String, String?>(mapOf(PeerSync.DEVICE_NAME to name, PeerSync.HUB to "127.0.0.1:${hub.localPort}"))
        return Device(name, store, media, PeerSync(prefs.asPrefs(), { store }, "m", media = { media }))
    }

    private fun Srs.mine(w: String, r: String, extra: String = "") =
        addCard(WordKey.furigana(w, r), "文", "meaning", "show", "1", 5, JSONObject(mapOf("Reading" to r)).toString().dropLast(1) + extra + "}", "kumapie")

    private fun live(s: Srs) = s.cards().map { it.word }.sorted()

    @Test fun cardsAndMediaReachEveryFullDeviceThroughTheHub() {
        val hubStore = store("hub")
        val hubMedia = File(dir, "hub-media").apply { mkdirs() }
        lateinit var h: HubServer
        h = HubServer(HubStore(File(dir, "hub.json"), "PC"), 0, InetAddress.getLoopbackAddress(), { d, _ -> h.allow(d) },
            cards = CardHub({ hubStore }, { hubMedia })).also { it.start(); servers += it }
        hubStore.mine("犬", "いぬ", ""","Image":"<img src=\"dog.jpg\">"""")
        File(hubMedia, "dog.jpg").writeText("DOG")

        val tab = device("Tab", h); val pc = device("Laptop", h)
        File(tab.media, "cat.ogg").writeText("MEOW")
        File(tab.media, "ダンダダン_第2期 猫.webp").writeText("PIC")
        val cat = tab.store.mine("猫", "ねこ", ""","Sentence Audio":"[audio:cat.ogg]","Video":"[audio:../evil.mp4]","Image":"<img src=\"ダンダダン_第2期 猫.webp\">"""")
        tab.store.rate(cat.id, 3)
        assertTrue(tab.peer.pair() is PeerSync.PairState.Paired)
        assertTrue(pc.peer.pair() is PeerSync.PairState.Paired)

        assertTrue(tab.peer.sync(), tab.peer.status())
        assertEquals(listOf("犬[いぬ]", "猫[ねこ]"), live(hubStore))
        assertEquals("MEOW", File(hubMedia, "cat.ogg").readText())
        assertFalse(File(dir, "evil.mp4").exists())
        assertEquals("DOG", File(tab.media, "dog.jpg").readText())
        assertEquals(listOf("犬[いぬ]", "猫[ねこ]"), live(tab.store))

        assertTrue(pc.peer.sync(), pc.peer.status())
        assertEquals(listOf("犬[いぬ]", "猫[ねこ]"), live(pc.store))
        assertEquals("MEOW", File(pc.media, "cat.ogg").readText())
        assertEquals("PIC", File(pc.media, "ダンダダン_第2期 猫.webp").readText(), "a Japanese file name travels as it is")
        assertTrue(pc.peer.sync())
        val pcCat = pc.store.cards().first { it.word == "猫[ねこ]" }
        assertTrue(pcCat.lastReview != null, "the tablet's review reached the PC once it had the card")

        pc.store.updateCard(pcCat.id, pcCat.word, "新しい文", pcCat.meaning, pcCat.fields, pcCat.tags + " " + Srs.DELETED, now = pcCat.modified + 1000)
        assertTrue(pc.peer.sync()); assertTrue(tab.peer.sync())
        assertEquals(listOf("犬[いぬ]"), live(tab.store))
        assertEquals(listOf("犬[いぬ]"), live(hubStore))

        val n = hubStore.cards().size
        assertTrue(tab.peer.sync()); assertTrue(pc.peer.sync())
        assertEquals(n, hubStore.cards().size, "nothing bounces or duplicates")
        assertEquals(2, tab.store.db.query("SELECT COUNT(*) FROM cards") { it.int(0) }.first())
    }

    @Test fun anOlderEditLosesAndManyCardsArriveInPages() {
        val hubStore = store("hub")
        lateinit var h: HubServer
        h = HubServer(HubStore(File(dir, "hub.json"), "PC"), 0, InetAddress.getLoopbackAddress(), { d, _ -> h.allow(d) },
            cards = CardHub({ hubStore }, { File(dir, "hub-media") })).also { it.start(); servers += it }
        repeat(CardHub.PAGE * 2 + 7) { hubStore.addCard("語$it", "", "", null, null, null, """{"Reading":"ご"}""", "", now = 1_000_000L + it) }
        val tab = device("Tab", h)
        assertTrue(tab.peer.pair() is PeerSync.PairState.Paired)
        assertTrue(tab.peer.sync(), tab.peer.status())
        assertEquals(CardHub.PAGE * 2 + 7, tab.store.cards().size)

        val c = tab.store.cards().first { it.word == "語0" }
        val hc = hubStore.cards().first { it.word == "語0" }
        hubStore.updateCard(hc.id, hc.word, "hub wins", hc.meaning, hc.fields, hc.tags, now = c.modified + 5000)
        tab.store.updateCard(c.id, c.word, "tab older", c.meaning, c.fields, c.tags, now = c.modified + 10)
        assertTrue(tab.peer.sync())
        assertEquals("hub wins", hubStore.cards().first { it.word == "語0" }.sentence)
        assertEquals("hub wins", tab.store.cards().first { it.word == "語0" }.sentence)
    }

    @Test fun aReinstalledDeviceGetsItsOwnCardsBackAndLateMediaArrivesOnALaterSync() {
        val hubStore = store("hub")
        val hubMedia = File(dir, "hub-media").apply { mkdirs() }
        lateinit var h: HubServer
        h = HubServer(HubStore(File(dir, "hub.json"), "PC"), 0, InetAddress.getLoopbackAddress(), { d, _ -> h.allow(d) },
            cards = CardHub({ hubStore }, { hubMedia })).also { it.start(); servers += it }
        val tab = device("Tab", h)
        File(tab.media, "late.ogg").writeText("LATE")
        tab.store.mine("鳥", "とり", ""","Sentence Audio":"[audio:late.ogg]"""")
        assertTrue(tab.peer.pair() is PeerSync.PairState.Paired)
        assertTrue(tab.peer.sync())
        assertEquals("LATE", File(hubMedia, "late.ogg").readText())

        hubStore.mine("魚", "さかな", ""","Image":"<img src=\"fish.jpg\">"""")
        val pc = device("Laptop", h)
        assertTrue(pc.peer.pair() is PeerSync.PairState.Paired)
        assertTrue(pc.peer.sync())
        assertFalse(File(pc.media, "fish.jpg").exists())
        File(hubMedia, "fish.jpg").writeText("FISH")
        assertTrue(pc.peer.sync())
        assertEquals("FISH", File(pc.media, "fish.jpg").readText(), "a file missing on the hub is fetched once it is there")

        val again = Srs(JdbcSqlDb(File(dir, "Tab2.db")).also { open += it }, "Tab")
        val prefs = HashMap<String, String?>(mapOf(PeerSync.DEVICE_NAME to "Tab", PeerSync.HUB to "127.0.0.1:${h.localPort}"))
        val fresh = PeerSync(prefs.asPrefs(), { again }, "m", media = { File(dir, "Tab2-media") })
        assertTrue(fresh.pair() is PeerSync.PairState.Paired)
        assertTrue(fresh.sync())
        assertEquals(listOf("魚[さかな]", "鳥[とり]"), live(again), "the same device name after a reinstall gets its own cards back")
        assertEquals("LATE", File(dir, "Tab2-media/late.ogg").readText())
    }

    @Test fun theTvGetsOnlyTodaysCardsSendsItsWorkAndKeepsNothing() {
        val hubStore = store("hub")
        val hubMedia = File(dir, "hub-media").apply { mkdirs() }
        lateinit var h: HubServer
        h = HubServer(HubStore(File(dir, "hub.json"), "PC"), 0, InetAddress.getLoopbackAddress(), { d, _ -> h.allow(d) },
            cards = CardHub({ hubStore }, { hubMedia }, limits = { kumahub.srs.ReviewLimits(newPerDay = 3) })).also { it.start(); servers += it }
        val now = System.currentTimeMillis()
        val words = (1..6).map { hubStore.addCard("新$it", "", "", null, null, null, """{"Reading":"しん","Frequency":"$it"}""", "", now = now - 100_000 + it) }
        File(hubMedia, "tv.jpg").writeText("TV")
        hubStore.updateCard(words[0].id, words[0].word, "", "", """{"Reading":"しん","Frequency":"1","Image":"<img src=\"tv.jpg\">"}""", "")
        val tvStore = store("TV")
        val tvMedia = File(dir, "TV-media")
        val prefs = HashMap<String, String?>(mapOf(PeerSync.DEVICE_NAME to "TV", PeerSync.HUB to "127.0.0.1:${h.localPort}"))
        val tv = PeerSync(prefs.asPrefs(), { tvStore }, "m", media = { tvMedia }, today = true)
        assertTrue(tv.pair() is PeerSync.PairState.Paired)
        assertTrue(tv.sync(), tv.status())
        assertEquals(listOf("新1", "新2", "新3"), live(tvStore))
        assertEquals("TV", File(tvMedia, "tv.jpg").readText())
        val (url, headers) = tv.mediaRequest("tv.jpg")!!
        val stream = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply { headers.forEach { (k, v) -> setRequestProperty(k, v) }; setRequestProperty("Range", "bytes=1-") }
        assertEquals(206, stream.responseCode, "the TV streams card media from the hub with ranges")
        assertEquals("V", stream.inputStream.readBytes().decodeToString())

        val done = tvStore.cards().first { it.word == "新1" }
        tvStore.rate(done.id, 3)
        tvStore.mine("猿", "さる")
        assertTrue(tv.sync())
        assertTrue(live(hubStore).contains("猿[さる]"), "a card mined on the TV reaches the hub")
        assertFalse(live(tvStore).contains("猿[さる]"), "and leaves the TV once the hub has it")
        val hubCard = hubStore.cards().first { it.word == "新1" }
        hubStore.rate(hubCard.id, 3)
        assertTrue(tv.sync())
        assertEquals(listOf("新2", "新3"), live(tvStore), "a card reviewed and sent is dropped; today's limit is shared")
    }

    @Test fun aCardMinedOnATvBehindTheTabletHubReachesThePc() {
        val pcStore = store("pc")
        lateinit var pc: HubServer
        pc = HubServer(HubStore(File(dir, "pc.json"), "PC"), 0, InetAddress.getLoopbackAddress(), { d, _ -> pc.allow(d) },
            cards = CardHub({ pcStore }, { File(dir, "pc-media") })).also { it.start(); servers += it }
        val tab = device("Tab", pc)
        lateinit var tabHub: HubServer
        tabHub = HubServer(HubStore(File(dir, "tab.json"), "Tab"), 0, InetAddress.getLoopbackAddress(), { d, _ -> tabHub.allow(d) },
            cards = CardHub({ tab.store }, { tab.media })).also { it.start(); servers += it }
        val tvStore = store("TV")
        val prefs = HashMap<String, String?>(mapOf(PeerSync.DEVICE_NAME to "TV", PeerSync.HUB to "127.0.0.1:${tabHub.localPort}"))
        val tv = PeerSync(prefs.asPrefs(), { tvStore }, "m", media = { File(dir, "TV-media") }, today = true)
        assertTrue(tv.pair() is PeerSync.PairState.Paired)
        assertTrue(tab.peer.pair() is PeerSync.PairState.Paired)
        tvStore.mine("蛙", "かえる")
        assertTrue(tv.sync())
        assertEquals(listOf("蛙[かえる]"), live(tab.store))
        assertTrue(tab.peer.sync())
        assertEquals(listOf("蛙[かえる]"), live(pcStore), "the tablet relays what its own devices sent")
        assertTrue(tab.peer.sync())
        assertEquals(1, pcStore.cards().size)
    }

    @Test fun readingContextsFromEveryDeviceAddUpOnEveryDevice() {
        val hubStore = store("hub")
        lateinit var h: HubServer
        h = HubServer(HubStore(File(dir, "hub.json"), "PC"), 0, InetAddress.getLoopbackAddress(), { d, _ -> h.allow(d) },
            cards = CardHub({ hubStore }, { File(dir, "hub-media") })).also { it.start(); servers += it }
        val tab = device("Tab", h); val pc = device("Laptop", h)
        val c = tab.store.mine("本", "ほん")
        tab.store.addContext(c.id, "Vol title", "3", 12, "本を読む", "/data/x/contexts/page12.webp")
        tab.store.addContext(c.id, "Vol title", "3", 40, "本がある", null)
        File(tab.media, "page12.webp").writeText("PAGE")
        assertTrue(tab.peer.pair() is PeerSync.PairState.Paired); assertTrue(pc.peer.pair() is PeerSync.PairState.Paired)
        assertTrue(tab.peer.sync()); assertTrue(pc.peer.sync())
        val there = pc.store.cards().single()
        assertEquals(listOf(12, 40), pc.store.contexts(there.id).mapNotNull { it.page }.sorted())
        assertEquals("PAGE", File(pc.media, "page12.webp").readText())
        pc.store.addContext(there.id, "Other", "1", 5, "本だ", null)
        assertTrue(pc.peer.sync()); assertTrue(tab.peer.sync())
        assertEquals(listOf(5, 12, 40), tab.store.contexts(c.id).mapNotNull { it.page }.sorted())
        assertTrue(pc.peer.sync())
        assertEquals(3, pc.store.contexts(there.id).size, "no duplicates after a round trip")
        assertEquals(File(pc.media, "page12.webp").path, pc.store.contexts(there.id).first { it.page == 12 }.image)
        val now = pc.store.cards().single()
        pc.store.updateCard(now.id, now.word, now.sentence, "PC meaning", now.fields, now.tags, now = now.modified + 60_000)
        assertTrue(pc.peer.sync())
        tab.store.addContext(c.id, "Late", "2", 77, "後で", null)
        assertTrue(tab.peer.sync()); assertTrue(pc.peer.sync())
        assertEquals("PC meaning", tab.store.cards().single().meaning, "a new context is not an edit")
        assertEquals("PC meaning", pc.store.cards().single().meaning)
        assertEquals(listOf(5, 12, 40, 77), pc.store.contexts(there.id).mapNotNull { it.page }.sorted())
    }
}
