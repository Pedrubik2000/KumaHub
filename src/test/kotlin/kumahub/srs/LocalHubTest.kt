package kumahub.srs

import kumahub.srs.hub.LocalHub
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class LocalHubTest {
    @TempDir lateinit var dir: File
    private val open = mutableListOf<SqlDb>()
    private var hub: LocalHub? = null
    @AfterEach fun closeAll() { hub?.stop(); open.forEach { it.close() } }

    private fun srs(n: String) = Srs(JdbcSqlDb(File(dir, "$n.db")).also { open += it }, n)

    private fun peer(name: String, s: Srs, at: String? = null) =
        PeerSync(HashMap<String, String?>(mapOf(PeerSync.DEVICE_NAME to name) + (at?.let { mapOf(PeerSync.HUB to it) } ?: emptyMap())).asPrefs(), { s }, "m", SyncProtocol.KUMAPIE)

    @Test fun aTabletPairsWithThePcHubAndThePcSeesItsCardsAfterItsOwnSync() {
        var changed = 0
        val h = LocalHub(File(dir, "hub/store.json"), "kumapie PC", SyncProtocol.KUMAPIE, port = 0, changed = { changed++ }).also { hub = it; it.start() }
        val pcSrs = srs("pc")
        val pc = peer("kumapie PC", pcSrs)
        h.join(pc)
        assertTrue(pc.sync(), pc.status())
        assertEquals(0, changed)

        val tabSrs = srs("tab")
        tabSrs.addCard("猫[ねこ]", "s", "m", null, null, null, JSONObject().put("Reading", "ねこ").toString())
        val tab = peer("tablet", tabSrs, "127.0.0.1:${h.server.localPort}")
        assertTrue(tab.pair() is PeerSync.PairState.Waiting)
        h.allow("tablet")
        assertTrue(tab.pair() is PeerSync.PairState.Paired)
        assertTrue(tab.sync(), tab.status())
        assertEquals(1, changed)

        assertTrue(pc.sync(), pc.status())
        assertEquals(listOf("猫\tねこ"), pcSrs.carded().map { it.first })
    }

    @Test fun afterARestartWithoutJoinThePcsOwnSyncIsNotAChange() {
        val first = LocalHub(File(dir, "hub/store.json"), "kumapie PC", SyncProtocol.KUMAPIE, port = 0).also { it.start() }
        val pc = peer("kumapie PC", srs("pc"))
        first.join(pc)
        first.stop()
        var changed = 0
        val again = LocalHub(File(dir, "hub/store.json"), "kumapie PC", SyncProtocol.KUMAPIE, port = 0, changed = { changed++ }).also { hub = it; it.start() }
        pc.adopt("127.0.0.1:${again.server.localPort}", requireNotNull(again.store.secretOf("kumapie PC")), again.name, again.store.app)
        assertTrue(pc.sync(), pc.status())
        assertEquals(0, changed)
    }
}
