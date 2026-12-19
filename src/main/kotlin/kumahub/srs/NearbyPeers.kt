package kumahub.srs

import kumahub.srs.hub.HubServer
import kumahub.srs.hub.HubStore
import org.json.JSONArray
import org.json.JSONObject

object NearbyPeers {
    const val PATH = "/nearby-peers"
    private const val MAX_NAME = 100

    data class Peer(val name: String, val secret: String)

    fun secret(a: String, secretA: String, b: String, secretB: String): String {
        val (x, y) = listOf(a to secretA, b to secretB).sortedBy { it.first }
        return PeerSync.sign(x.second + y.second, "nearby\n${x.first}\n${y.first}".toByteArray())
    }

    fun wrap(key: String, name: String, hex: String): String {
        val mask = PeerSync.sign(key, "nearby-wrap\n$name".toByteArray())
        require(hex.length == mask.length) { "wrap: length" }
        return hex.chunked(2).zip(mask.chunked(2)) { a, b -> "%02x".format(a.toInt(16) xor b.toInt(16)) }.joinToString("")
    }

    fun routes(server: HubServer, store: HubStore) = server.route(PATH) { c -> answer(store, c.device, c.body) }

    fun answer(store: HubStore, device: String, body: ByteArray): HubServer.Reply {
        val name = runCatching { JSONObject(String(body, Charsets.UTF_8)).optString("name").trim() }.getOrDefault("")
        if (name.isEmpty() || name.length > MAX_NAME) return HubServer.Reply(400, ByteArray(0))
        val mine = store.secretOf(device) ?: return HubServer.Reply(403, ByteArray(0))
        if (store.secretsOf(device).size > 1) return HubServer.Reply(409, ByteArray(0))
        store.setNearbyName(device, name)
        val names = store.nearbyNames()
        val taken = names.values.groupingBy { it }.eachCount()
        val peers = JSONArray()
        names.toSortedMap().forEach { (d, n) ->
            if (d == device || n == name || taken.getValue(n) > 1 || store.secretsOf(d).size > 1) return@forEach
            store.secretOf(d)?.let { peers.put(JSONObject().put("name", n).put("secret", wrap(mine, n, secret(device, mine, d, it)))) }
        }
        return HubServer.Reply(200, JSONObject().put("peers", peers).toString().toByteArray())
    }

    fun ask(hub: String, device: String, hubSecret: String, name: String): List<Peer>? {
        val c = PeerSync.open(hub, PATH, device, hubSecret, JSONObject().put("name", name).toString().toByteArray())
        try {
            if (c.responseCode == 404 || c.responseCode == 409) return null
            check(c.responseCode == 200) { "$PATH: ${c.responseCode}" }
            val body = c.inputStream.use { it.readBytes() }
            check(PeerSync.verify(hubSecret, body, c.getHeaderField("X-Sig"))) { "$PATH: wrong signature" }
            val a = JSONObject(String(body, Charsets.UTF_8)).getJSONArray("peers")
            return (0 until a.length()).map { i ->
                a.getJSONObject(i).let { o -> o.getString("name").let { n -> Peer(n, wrap(hubSecret, n, o.getString("secret"))) } }
            }
        } finally {
            c.disconnect()
        }
    }
}
