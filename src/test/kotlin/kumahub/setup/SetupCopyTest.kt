package kumahub.setup

import kumahub.settings.SettingsSync
import kumahub.srs.hub.HubServer
import kumahub.srs.hub.HubStore
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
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

    @Test fun aSiblingPullsTheSettingsOnceInTheSettingsPartShape() {
        val pull = SiblingPull({ "Tab" }, { 5_000L })
        val name = { k: String -> if (k == "rd_token" || k == "addons") "shared.$k" else null }
        val a = pull.answer("Tab kumahon", mapOf("rd_token" to "t0k", "addons" to setOf("b", "a"), "secret_other" to "no"), name)!!
        val part = a.getJSONObject(SettingsSync.PART)
        assertEquals(setOf("shared.rd_token", "shared.addons"), part.keys().asSequence().toSet())
        assertEquals("t0k", part.getJSONObject("shared.rd_token").getString("v"))
        assertEquals(5_000L, part.getJSONObject("shared.rd_token").getLong("t"))
        assertEquals("Tab", part.getJSONObject("shared.rd_token").getString("by"))
        assertNull(pull.answer("Tab kumahon", emptyMap(), name))
        pull.again("Tab kumahon")
        assertNotNull(pull.answer("Tab kumahon", emptyMap(), name))
        assertTrue(JSONObject(a.toString()).has("settings"))
    }
}
