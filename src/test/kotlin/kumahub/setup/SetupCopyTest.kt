package kumahub.setup

import kumahub.settings.SettingsSync
import kumahub.srs.hub.HubServer
import kumahub.srs.hub.HubStore
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress

class SetupCopyTest {
    @TempDir lateinit var dir: File
    private var server: HubServer? = null
    @AfterEach fun stop() { server?.stop() }

    private val secret = "ab".repeat(32)
    private val bundle = SetupCopy.Bundle(
        mapOf("keys" to mapOf("rd_token" to "t0k", "addons" to setOf("b", "a")), "anilist" to mapOf("anilist_user" to "pedro", "x" to true)),
        mapOf("keys" to "Real-Debrid", "anilist" to "pedro"),
    )

    private fun start(host: SetupHost): String {
        val store = HubStore(File(dir, "hub.json"), "Hub").also { it.addPeer("Tab", secret) }
        val s = HubServer(store, 0, InetAddress.getLoopbackAddress(), setup = { d, secrets, sig, body -> host.serve(secrets, d, sig, body) { bundle } })
        s.start(); server = s
        return "127.0.0.1:${s.localPort}"
    }

    @Test fun sealOpensOnlyWithTheRightSecretAndKey() {
        val mine = SetupCopy.ephemeral()
        val sealed = SetupCopy.seal(secret, mine.public.encoded, "hello".toByteArray())
        assertEquals("hello", String(SetupCopy.open(secret, mine, sealed)))
        assertTrue(runCatching { SetupCopy.open("cd".repeat(32), mine, sealed) }.isFailure)
        assertTrue(runCatching { SetupCopy.open(secret, SetupCopy.ephemeral(), sealed) }.isFailure)
    }

    @Test fun aGrantedDeviceFetchesTheBundleOnceAndCopiesTheTickedKeys() {
        val mine = SetupCopy.ephemeral()
        val address = start(SetupHost().also { it.grant("Tab", SetupCopy.pub(mine)) })
        val got = SetupCopy.fetch(address, "Tab", secret, mine) as SetupCopy.Got.Ok
        assertEquals("Real-Debrid", got.bundle.summary["keys"])
        assertEquals(listOf("a", "b"), got.bundle.parts.getValue("keys")["addons"])
        val written = LinkedHashMap<String, Any?>()
        val copied = SetupCopy.copy(got.bundle, setOf("keys"), { _, k, _ -> k != "addons" }) { k, v -> written[k] = v }
        assertEquals(listOf("rd_token"), copied)
        assertEquals(mapOf("rd_token" to "t0k"), written)
        assertTrue(SetupCopy.fetch(address, "Tab", secret, mine) is SetupCopy.Got.Failed)
    }

    @Test fun anExpiredWindowIsRefused() {
        var t = 1_000L
        val host = SetupHost(1_000, { t })
        val mine = SetupCopy.ephemeral()
        host.grant("Tab", SetupCopy.pub(mine))
        val address = start(host)
        t += 1_001
        assertTrue(SetupCopy.fetch(address, "Tab", secret, mine) is SetupCopy.Got.Failed)
    }

    @Test fun aWrongSecretOrAnOldHubIsRefused() {
        val mine = SetupCopy.ephemeral()
        val host = SetupHost().also { it.grant("Tab", SetupCopy.pub(mine)) }
        val address = start(host)
        assertTrue(SetupCopy.fetch(address, "Tab", "cd".repeat(32), mine) is SetupCopy.Got.Failed)
        assertTrue(SetupCopy.fetch(address, "Tab", secret, mine) is SetupCopy.Got.Ok)
        val bare = HubServer(HubStore(File(dir, "bare.json"), "Hub").also { it.addPeer("Tab", secret) }, 0, InetAddress.getLoopbackAddress()).also { it.start() }
        try { assertTrue(SetupCopy.fetch("127.0.0.1:${bare.localPort}", "Tab", secret, mine) is SetupCopy.Got.Old) } finally { bare.stop() }
    }

    @Test fun theWireKeepsTheKumapiePartsAndSummaryShape() {
        val o = bundle.toJson()
        assertEquals("t0k", o.getJSONObject("parts").getJSONObject("keys").getString("rd_token"))
        assertEquals(listOf("a", "b"), o.getJSONObject("parts").getJSONObject("keys").getJSONArray("addons").toList())
        assertEquals("pedro", o.getJSONObject("summary").getString("anilist"))
    }

    @Test fun nullsBlanksNumbersAndListsGoOnTheWireAsAndroidReadsThem() {
        val b = SetupCopy.Bundle(mapOf("g" to mapOf("n" to null, "blank" to " ", "i" to 7, "l" to 8_000_000_000L, "s" to listOf(1, "x", null), "u" to "keep")))
        val back = SetupCopy.read(JSONObject(b.toJson().toString()))
        assertEquals(mapOf("i" to 7, "l" to 8_000_000_000L, "s" to listOf("1", "x"), "u" to "keep"), back.parts["g"])
        assertTrue(SetupCopy.Bundle(mapOf("g" to mapOf("n" to null))).toJson().getJSONObject("parts").length() == 0)
    }

    @Test fun anUnknownKeyIsNotCopied() {
        val put = ArrayList<String>()
        val copied = SetupCopy.copy(bundle, setOf("keys", "anilist"), { _, k, _ -> k == "rd_token" }) { k, _ -> put += k }
        assertEquals(listOf("rd_token"), copied)
        assertEquals(copied, put)
    }

    private val pullSecret = "ef".repeat(32)
    private val name = { k: String -> if (k == "rd_token" || k == "addons") "shared.$k" else null }
    private val values = mapOf<String, Pair<Any?, Long>>("rd_token" to ("t0k" to 42L), "addons" to (setOf("b", "a") to 7L), "nothing" to (null to 9L), "secret_other" to ("no" to 1L))
    private fun sig(body: ByteArray, secret: String = pullSecret) = kumahub.srs.PeerSync.sign(secret, kumahub.srs.PeerSync.routeBytes(SiblingPull.PATH, body))

    private val mine = SetupCopy.ephemeral()
    private fun ask(pull: SiblingPull, who: String = "Tab kumahon", body: ByteArray = pull.request(who, mine), secret: String = pullSecret, values: Map<String, Pair<Any?, Long>> = this.values) =
        pull.answer(who, listOf(pullSecret), sig(body, secret), body, values, name)

    @Test fun aSiblingPullsTheSettingsOnceWithTheirRealTimes() {
        val f = File(dir, "pulled.txt")
        val pull = SiblingPull({ "Tab" }, f)
        val r = ask(pull)
        assertEquals(200, r.status)
        assertTrue(kumahub.srs.PeerSync.verify(pullSecret, kumahub.srs.PeerSync.routeBytes(SiblingPull.PATH, r.body), r.sig))
        assertTrue("t0k" !in String(r.body), "the answer is sealed")
        val part = JSONObject(String(SetupCopy.open(pullSecret, mine, r.body))).getJSONObject(SettingsSync.PART)
        assertEquals(setOf("shared.rd_token", "shared.addons"), part.keys().asSequence().toSet())
        assertEquals(42L, part.getJSONObject("shared.rd_token").getLong("t"))
        assertEquals("Tab", part.getJSONObject("shared.rd_token").getString("by"))
        assertEquals(410, ask(pull).status)
        assertEquals(410, ask(SiblingPull({ "Tab" }, f)).status)
        SiblingPull({ "Tab" }, f).also { it.again("Tab kumahon") }
        assertEquals(200, ask(SiblingPull({ "Tab" }, f)).status)
    }

    @Test fun anUnverifiedCallerCannotUseUpThePull() {
        val pull = SiblingPull({ "Tab" })
        val body = pull.request("Tab kumahon", mine)
        assertEquals(403, ask(pull, body = body, secret = "00".repeat(32)).status)
        assertEquals(403, pull.answer("Tab kumahon", emptyList(), null, body, values, name).status)
        assertEquals(200, ask(pull, body = body).status)
    }

    @Test fun aCapturedRequestCannotBeReplayedForAnotherDeviceOrLater() {
        var clock = 1_000_000L
        val pull = SiblingPull({ "Tab" }, now = { clock })
        val body = pull.request("Tab kumahon", mine)
        assertEquals(403, pull.answer("Phone kumahon", listOf(pullSecret), sig(body), body, values, name).status)
        clock += SiblingPull.FRESH_MS + 1
        assertEquals(403, ask(pull, body = body).status)
        clock -= SiblingPull.FRESH_MS + 1
        assertEquals(200, ask(pull, body = body).status)
    }

    @Test fun anUnreadablePulledListRefusesEveryPull() {
        val f = File(dir, "pulled-held.txt").apply { writeText("Old kumahon\n") }
        val held = runCatching { java.nio.channels.FileChannel.open(f.toPath(), java.nio.file.StandardOpenOption.READ, com.sun.nio.file.ExtendedOpenOption.NOSHARE_READ) }.getOrNull()
        if (held == null) { println("skipped: this OS has no NOSHARE_READ"); return }
        val pull = held.use { SiblingPull({ "Tab" }, f) }
        assertEquals(503, ask(pull).status)
    }

    @Test fun aPullThatCannotBeSavedIsNotUsedUp() {
        val f = File(dir, "pulled-is-a-folder").apply { mkdirs() }
        val pull = SiblingPull({ "Tab" }, f)
        assertEquals(500, ask(pull).status)
        assertEquals(500, ask(pull).status)
    }

    @Test fun blanksAndEmptyListsAreNotSent() {
        val r = ask(SiblingPull({ "Tab" }), values = mapOf("rd_token" to ("  " to 5L), "addons" to (emptySet<String>() to 6L)))
        assertEquals(0, JSONObject(String(SetupCopy.open(pullSecret, mine, r.body))).getJSONObject(SettingsSync.PART).length())
    }
}
