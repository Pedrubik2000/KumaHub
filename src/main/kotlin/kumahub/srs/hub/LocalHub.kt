package kumahub.srs.hub

import kumahub.srs.PeerSync
import java.io.File
import java.net.InetAddress
import java.security.SecureRandom

class LocalHub(
    file: File,
    val name: String,
    app: String,
    port: Int = HubServer.PORT,
    bind: InetAddress? = null,
    log: (String) -> Unit = {},
    private val changed: () -> Unit = {},
    cards: CardHub? = null,
    setup: ((device: String?, secrets: List<String>, sig: String?, body: ByteArray) -> HubServer.Reply)? = null,
) {
    val store = HubStore(file, name, person = "me", app = app, log = log)
    val server = HubServer(store, port, bind, log = log, merger = { r -> store.merge(r).also { if (r.optString("device") != mine) changed() } }, setup = setup, cards = cards)

    @Volatile private var mine: String? = name

    fun start() = server.start()

    fun stop() = server.stop()

    fun join(peer: PeerSync) {
        val me = peer.deviceName()
        val secret = store.secretOf(me) ?: ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        store.addPeer(me, secret)
        mine = me
        peer.adopt("127.0.0.1:${server.localPort}", secret, name, store.app)
    }

    fun allow(device: String) {
        server.asked().firstOrNull { it.device == device }?.let { store.addPeer(it.device, it.secret) }
        server.deny(device)
    }
}
