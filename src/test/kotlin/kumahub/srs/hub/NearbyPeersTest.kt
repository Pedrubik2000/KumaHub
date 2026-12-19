package kumahub.srs.hub

import kumahub.srs.NearbyPeers
import kumahub.srs.SyncProtocol
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress

class NearbyPeersTest {
    @TempDir lateinit var dir: File
    private val servers = mutableListOf<HubServer>()
    @AfterEach fun stopAll() { servers.forEach { it.stop() } }

    private val tab = "SM-T970 kumahon"
    private val phone = "Pixel 8a kumahon"
    private val old = "Old phone kumahon"
    private val secrets = mapOf(tab to "a".repeat(64), phone to "b".repeat(64), old to "c".repeat(64))

    private fun store() = HubStore(File(dir, "hub.json"), "PC", person = "me", app = SyncProtocol.KUMAPIE)

    private fun hub(store: HubStore = store()): Pair<HubStore, String> {
        secrets.forEach { (d, s) -> store.addPeer(d, s) }
        val s = HubServer(store, 0, InetAddress.getLoopbackAddress()).also { it.start(); servers += it }
        return store to "127.0.0.1:${s.localPort}"
    }

    private fun ask(at: String, device: String, name: String) = NearbyPeers.ask(at, device, secrets.getValue(device), name)

    @Test fun `two devices on one hub get one shared secret`() {
        val (_, at) = hub()
        assertEquals(emptyList<NearbyPeers.Peer>(), ask(at, tab, "Galaxy Tab"))
        val fromPhone = ask(at, phone, "Pixel 8a")!!.single()
        val fromTab = ask(at, tab, "Galaxy Tab")!!.single()
        assertEquals("Galaxy Tab", fromPhone.name)
        assertEquals("Pixel 8a", fromTab.name)
        assertEquals(fromPhone.secret, fromTab.secret)
        assertEquals(NearbyPeers.secret(tab, secrets.getValue(tab), phone, secrets.getValue(phone)), fromTab.secret)
    }

    @Test fun `each pair has its own secret`() {
        val (_, at) = hub()
        ask(at, phone, "Pixel 8a"); ask(at, old, "Old phone")
        val peers = ask(at, tab, "Galaxy Tab")!!.associate { it.name to it.secret }
        assertEquals(setOf("Pixel 8a", "Old phone"), peers.keys)
        assertNotEquals(peers["Pixel 8a"], peers["Old phone"])
    }

    @Test fun `a device removed from the hub is dropped and its name forgotten`() {
        val (store, at) = hub()
        ask(at, phone, "Pixel 8a")
        store.removePeer(phone)
        assertEquals(emptyList<NearbyPeers.Peer>(), ask(at, tab, "Galaxy Tab"))
        assertTrue(phone !in store.nearbyNames())
    }

    @Test fun `names survive a restart of the hub`() {
        val (_, at) = hub()
        ask(at, phone, "Pixel 8a")
        servers.forEach { it.stop() }
        val (_, again) = hub(store())
        assertEquals("Pixel 8a", ask(again, tab, "Galaxy Tab")!!.single().name)
    }

    @Test fun `an unpaired device or a wrong secret gets nothing`() {
        val (_, at) = hub()
        assertThrows<IllegalStateException> { NearbyPeers.ask(at, "Stranger", "d".repeat(64), "Stranger") }
        assertThrows<IllegalStateException> { NearbyPeers.ask(at, tab, "e".repeat(64), "Galaxy Tab") }
    }

    @Test fun `the secret never travels as it is`() {
        val (store, at) = hub()
        ask(at, phone, "Pixel 8a")
        val raw = String(NearbyPeers.answer(store, tab, "{\"name\":\"Galaxy Tab\"}".toByteArray()).body)
        val derived = NearbyPeers.secret(tab, secrets.getValue(tab), phone, secrets.getValue(phone))
        assertTrue(derived !in raw)
    }

    @Test fun `two devices with one Nearby name are given to nobody`() {
        val (_, at) = hub()
        ask(at, phone, "Phone"); ask(at, old, "Phone")
        assertEquals(emptyList<NearbyPeers.Peer>(), ask(at, tab, "Galaxy Tab"))
    }

    @Test fun `a device in the middle of pairing again gets nothing yet`() {
        val (store, at) = hub()
        ask(at, phone, "Pixel 8a")
        store.addPeer(tab, "f".repeat(64))
        assertNull(ask(at, tab, "Galaxy Tab"))
        assertEquals(emptyList<NearbyPeers.Peer>(), ask(at, phone, "Pixel 8a"))
    }

    @Test fun `a bad name is refused`() {
        val (_, at) = hub()
        assertThrows<IllegalStateException> { ask(at, tab, " ") }
        assertThrows<IllegalStateException> { ask(at, tab, "x".repeat(101)) }
    }
}
