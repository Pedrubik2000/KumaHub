package kumahub.srs.hub

import kumahub.srs.PeerSync
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class HubRoutesTest {
    @TempDir lateinit var dir: File
    private val servers = mutableListOf<HubServer>()
    @AfterEach fun stopAll() { servers.forEach { it.stop() } }

    private fun server(name: String) = HubServer(HubStore(File(dir, "$name.json"), name, person = "me", app = "kumahon"), 0, InetAddress.getLoopbackAddress())
        .also { it.start(); servers += it }

    private fun HubServer.at() = "127.0.0.1:$localPort"

    @Test fun routesNeedPairingAndTheSignatureAndSignTheirAnswer() {
        val hub = server("Hub").apply { store.addPeer("Tab", "s1"); route("/have") { c -> HubServer.Reply(200, JSONObject().put("vol", c.query["vol"]).put("by", c.device).toString().toByteArray()) } }
        assertEquals(403, PeerSync.open(hub.at(), "/have?vol=3", "Stranger", "s1").responseCode)
        assertEquals(403, PeerSync.open(hub.at(), "/have?vol=3", "Tab", "wrong").responseCode)
        val ok = PeerSync.open(hub.at(), "/have?vol=3", "Tab", "s1", "{}".toByteArray())
        assertEquals(200, ok.responseCode)
        val body = ok.inputStream.readBytes()
        assertEquals("3", JSONObject(String(body)).getString("vol"))
        assertTrue(PeerSync.verify("s1", body, ok.getHeaderField("X-Sig")))
        assertEquals(404, PeerSync.open(hub.at(), "/nope", "Tab", "s1").responseCode)
    }

    @Test fun hachidoriRelayForwardsTheBodyToThePcAppAndSignsItsAnswer() {
        val pc = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        pc.createContext("/hd/call") { x ->
            val got = x.requestBody.readBytes()
            val out = if (JSONObject(String(got)).getString("fn") == "hdw_lookup") "{\"echo\":${String(got)}}".toByteArray() else "nope".toByteArray()
            x.sendResponseHeaders(if (out.size == 4) 403 else 200, out.size.toLong()); x.responseBody.use { it.write(out) }
        }
        pc.createContext("/hd/stream") { x ->
            val ok = String(x.requestBody.readBytes()).contains("path")
            x.sendResponseHeaders(if (ok) 200 else 404, if (ok) 3 else -1); x.responseBody.use { if (ok) it.write("abc".toByteArray()) }
        }
        pc.start()
        try {
            val hub = server("Hub").apply { store.addPeer("Tab", "s1"); relayHachidori(pc.address.port) }
            assertEquals("abc", String(PeerSync.open(hub.at(), "/hd/stream", "Tab", "s1", "{\"path\":\"/dicts/x\"}".toByteArray()).inputStream.readBytes()))
            val call = "{\"fn\":\"hdw_lookup\",\"args\":[\"食べた\"]}".toByteArray()
            assertEquals(403, PeerSync.open(hub.at(), "/hd/call", "Tab", "wrong", call).responseCode)
            val ok = PeerSync.open(hub.at(), "/hd/call", "Tab", "s1", call)
            assertEquals(200, ok.responseCode)
            val body = ok.inputStream.readBytes()
            assertEquals("食べた", JSONObject(String(body)).getJSONObject("echo").getJSONArray("args").getString(0))
            assertTrue(PeerSync.verify("s1", body, ok.getHeaderField("X-Sig")))
            assertEquals(403, PeerSync.open(hub.at(), "/hd/call", "Tab", "s1", "{\"fn\":\"hdw_import\"}".toByteArray()).responseCode)
            val big = "{\"fn\":\"hdw_import\",\"pad\":\"${"x".repeat(2 shl 20)}\"}".toByteArray()
            assertEquals(403, PeerSync.open(hub.at(), "/hd/call", "Tab", "s1", big).responseCode, "a 2 MB long call reaches the PC app (no 413)")
            assertEquals(404, PeerSync.open(hub.at(), "/hd/stream", "Tab", "s1", "{}".toByteArray()).responseCode)
        } finally { pc.stop(0) }
        val dead = server("Dead").apply { store.addPeer("Tab", "s1"); relayHachidori(1) }
        assertEquals(502, PeerSync.open(dead.at(), "/hd/call", "Tab", "s1", "{}".toByteArray()).responseCode)
    }

    @Test fun aSignedCallTellsWhereThePeerIsAndTheStoreKeepsIt() {
        var from = ""
        val hub = server("Hub").apply { store.addPeer("Tab", "s1"); route("/where") { c -> from = c.from; HubServer.Reply(200, ByteArray(0)) } }
        assertEquals(403, PeerSync.open(hub.at(), "/where", "Tab", "wrong").responseCode)
        assertEquals(null, hub.store.addressOf("Tab"))
        assertEquals(200, PeerSync.open(hub.at(), "/where", "Tab", "s1").responseCode)
        assertEquals("127.0.0.1", from)
        assertEquals("127.0.0.1", hub.store.addressOf("Tab"))
        assertEquals("127.0.0.1", HubStore(File(dir, "Hub.json"), "Hub", person = "me", app = "kumahon").addressOf("Tab"))
        hub.store.removePeer("Tab")
        assertEquals(null, hub.store.addressOf("Tab"))
    }

    @Test fun filesStreamWholeOrFromARange() {
        val data = ByteArray(300_000) { (it % 251).toByte() }
        val f = File(dir, "vol.cbz").apply { writeBytes(data) }
        val hub = server("Hub").apply { store.addPeer("Tab", "s1"); route("/vol") { HubServer.Reply(200, ByteArray(0), file = f) } }
        PeerSync.open(hub.at(), "/vol", "Tab", "s1").run {
            assertEquals(200, responseCode); assertEquals("300000", getHeaderField("Content-Length")); assertArrayEquals(data, inputStream.readBytes())
        }
        PeerSync.open(hub.at(), "/vol", "Tab", "s1", from = 123_456).run {
            assertEquals(206, responseCode); assertEquals("bytes 123456-299999/300000", getHeaderField("Content-Range"))
            assertArrayEquals(data.copyOfRange(123_456, data.size), inputStream.readBytes())
        }
        assertEquals(416, PeerSync.open(hub.at(), "/vol", "Tab", "s1", from = 300_000).responseCode)
        PeerSync.open(hub.at(), "/vol", "Tab", "s1").run {
            setRequestProperty("Range", "bytes=-100")
            assertEquals(206, responseCode); assertArrayEquals(data.copyOfRange(299_900, data.size), inputStream.readBytes())
        }
        PeerSync.open(hub.at(), "/vol", "Tab", "s1").run { setRequestProperty("Range", "bytes=99999999999999999999-"); assertEquals(416, responseCode) }
        f.delete()
        assertEquals(404, PeerSync.open(hub.at(), "/vol", "Tab", "s1").responseCode)
        assertEquals(400, PeerSync.open(hub.at(), "/vol?x=%zz", "Tab", "s1").responseCode)
    }

    @Test fun aRouteRelaysAStreamFromAnotherDeviceWithItsRange() {
        val data = ByteArray(300_000) { (it % 251).toByte() }
        val f = File(dir, "ep.mkv").apply { writeBytes(data) }
        val phone = server("Phone").apply { store.addPeer("Hub", "s2"); route("/file") { HubServer.Reply(200, ByteArray(0), file = f) } }
        val hub = server("Hub").apply {
            store.addPeer("Tab", "s1")
            route("/relay") {
                HubServer.Reply(200, ByteArray(0), open = { range ->
                    val u = PeerSync.open(phone.at(), "/file", "Hub", "s2").apply { range?.let { setRequestProperty("Range", it) } }
                    HubServer.Upstream(u.responseCode, u.contentLengthLong, u.getHeaderField("Content-Range"), u.inputStream)
                })
            }
            route("/broken") { HubServer.Reply(200, ByteArray(0), open = { error("phone gone") }) }
        }
        PeerSync.open(hub.at(), "/relay", "Tab", "s1").run {
            assertEquals(200, responseCode); assertEquals("300000", getHeaderField("Content-Length")); assertArrayEquals(data, inputStream.readBytes())
        }
        PeerSync.open(hub.at(), "/relay", "Tab", "s1", from = 123_456).run {
            assertEquals(206, responseCode); assertEquals("bytes 123456-299999/300000", getHeaderField("Content-Range")); assertEquals("bytes", getHeaderField("Accept-Ranges"))
            assertArrayEquals(data.copyOfRange(123_456, data.size), inputStream.readBytes())
        }
        assertEquals(502, PeerSync.open(hub.at(), "/broken", "Tab", "s1").responseCode)
        assertEquals(403, PeerSync.open(hub.at(), "/relay", "Tab", "wrong").responseCode)
    }

    @Test fun unknownPathsAnswerBeforeTheBody() {
        val hub = server("Hub")
        java.net.Socket("127.0.0.1", hub.localPort).use { s ->
            s.getOutputStream().write("POST /x HTTP/1.1\r\nContent-Length: 67108864\r\n\r\n".toByteArray())
            s.soTimeout = 3_000
            assertTrue(String(s.getInputStream().readNBytes(12)).startsWith("HTTP/1.1 404"))
        }
    }

    @Test fun aSlowRouteDoesNotBlockPairing() {
        val release = CountDownLatch(1)
        val hub = server("Hub").apply { store.addPeer("Tab", "s1"); route("/slow") { release.await(10, TimeUnit.SECONDS); HubServer.Reply(200, ByteArray(0)) } }
        val slow = thread { PeerSync.open(hub.at(), "/slow", "Tab", "s1").responseCode }
        Thread.sleep(200)
        val t0 = System.nanoTime()
        val other = HubStore(File(dir, "o.json"), "Other", person = "me", app = "kumahon")
        assertTrue(PeerSync.pairPeer(hub.at(), other, "s2") is PeerSync.PairState.Waiting)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 5_000)
        release.countDown(); slow.join()
    }

    @Test fun oneAllowPairsBothWays() {
        val a = server("PC")
        val b = server("Tablet").apply { route("/have") { HubServer.Reply(200, "{}".toByteArray()) } }
        a.route("/have") { HubServer.Reply(200, "{}".toByteArray()) }
        val secret = PeerSync.newSecret()
        val waiting = PeerSync.pairPeer(b.at(), a.store, secret)
        assertEquals(PeerSync.code(secret), (waiting as PeerSync.PairState.Waiting).code)
        assertEquals(listOf("PC"), b.waiting().map { it.device })
        b.allow("PC")
        assertEquals(PeerSync.PairState.Paired("Tablet"), PeerSync.pairPeer(b.at(), a.store, secret))
        assertEquals(200, PeerSync.open(b.at(), "/have", "PC", a.store.secretOf("Tablet")!!).responseCode)
        assertEquals(200, PeerSync.open(a.at(), "/have", "Tablet", b.store.secretOf("PC")!!).responseCode)
        assertEquals(setOf("PC"), b.store.peers())
        b.store.removePeer("PC")
        assertEquals(emptySet<String>(), b.store.peers())
        assertEquals(403, PeerSync.open(b.at(), "/have", "PC", a.store.secretOf("Tablet")!!).responseCode)
    }
}
