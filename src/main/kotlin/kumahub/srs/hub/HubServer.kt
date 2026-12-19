package kumahub.srs.hub

import kumahub.srs.PeerSync
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class HubServer(
    val store: HubStore,
    private val port: Int = PORT,
    private val bind: InetAddress? = null,
    var onPairRequest: (device: String, code: String) -> Unit = { _, _ -> },
    private val log: (String) -> Unit = {},
    private val deadlineMs: Long = DEADLINE_MS,
    private val perMiBMs: Long = 1_000L,
    private val gate: (String) -> Reply? = { null },
    private val setup: ((device: String?, secrets: List<String>, sig: String?, body: ByteArray) -> Reply)? = null,
    private val tr: (String) -> String = { it },
    private val onChange: () -> Unit = {},
    private val merger: ((JSONObject) -> JSONObject)? = null,
    private val cards: CardHub? = null,
) {
    companion object {
        const val PORT = 47823
        const val MAX_BODY = 64 shl 20
        const val MAX_LINE = 8 * 1024
        const val MAX_HEADERS = 64
        const val MAX_PAIR_BODY = 4 * 1024
        const val MAX_DEVICE = 100
        const val MAX_ASKING = 8
        const val MAX_CONNECTIONS = 32
        const val MAX_STREAMS = 4
        const val MAX_ROUTE_BODY = 1 shl 20
        private const val STUCK_MS = 30_000L
        private val BUILT_IN = setOf("/pair", "/sync", "/setup")
        const val SIBLING = " kumahon"
        const val DEADLINE_MS = 60_000L
        private const val DRAIN_MS = 2_000L
        private const val STALE_MS = 20_000L
        private const val DEAD_MS = 120_000L
        private const val CONFLICT_MS = 600_000L
        const val TWO = "Two devices asked with the same name: pair again."
        private const val NOT_PAIRED = "Not paired: allow this device on the other one first."
        private const val WRONG_SIG = "Wrong signature: pair the devices again."
    }

    class Asking(val device: String, val secret: String, val pub: String, val code: String = PeerSync.code(secret)) {
        @Volatile var seen = 0L
    }

    class Reply(val status: Int, val body: ByteArray, val sig: String? = null, val file: File? = null, val open: ((String?) -> Upstream)? = null)

    class Upstream(val status: Int, val length: Long, val contentRange: String?, val input: InputStream)

    class Call(val device: String, val path: String, val query: Map<String, String>, val body: ByteArray, val from: String = "")

    private val routes = ConcurrentHashMap<String, (Call) -> Reply>()

    private val limits = ConcurrentHashMap<String, Int>()

    fun route(path: String, maxBody: Int = MAX_ROUTE_BODY, handler: (Call) -> Reply) { limits[path] = maxBody; routes[path] = handler }

    init {
        cards?.routes(this)
        kumahub.srs.NearbyPeers.routes(this, store)
        route("/sibling", MAX_PAIR_BODY) { c ->
            val secret = JSONObject(String(c.body, Charsets.UTF_8)).optString("secret")
            when {
                c.device.endsWith(SIBLING) -> Reply(403, ByteArray(0))
                secret.length !in 32..256 -> Reply(400, ByteArray(0))
                else -> {
                    val name = c.device + SIBLING
                    store.removePeer(name); store.addPeer(name, secret); onChange()
                    Reply(200, JSONObject().put("device", name).put("hub", store.hubName).toString().toByteArray())
                }
            }
        }
    }

    private val asking = ArrayList<Asking>()
    private val conflicts = HashMap<String, Long>()
    private var socket: ServerSocket? = null
    private var acceptor: Thread? = null
    private val open = ConcurrentHashMap.newKeySet<Socket>()
    private val busy = AtomicInteger()
    private val streams = AtomicInteger()
    private val serial = Any()

    val localPort: Int get() = socket?.localPort ?: -1
    val running: Boolean @Synchronized get() = socket != null

    @Synchronized fun start() {
        if (socket != null) return
        val s = ServerSocket(port, 50, bind)
        socket = s
        acceptor = thread(isDaemon = true, name = "kumahon-hub") {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                if (busy.incrementAndGet() > MAX_CONNECTIONS) { busy.decrementAndGet(); runCatching { c.close() }; continue }
                open += c
                thread(isDaemon = true, name = "kumahon-hub-call") {
                    try { runCatching { c.use { handle(it) } }.onFailure { log("hub: $it") } } finally { open -= c; busy.decrementAndGet() }
                }
            }
        }
        log("hub: answering on port ${s.localPort}")
    }
    @Volatile private var partsLogged = false

    fun stop(wait: Boolean = true) {
        val t = synchronized(this) { runCatching { socket?.close() }; socket = null; open.forEach { runCatching { it.close() } }; acceptor.also { acceptor = null } }
        if (wait && t != null && t !== Thread.currentThread()) runCatching { t.join(5_000) }
    }

    fun waiting(now: Long = System.currentTimeMillis()): List<Asking> = synchronized(asking) { asking.filter { now - it.seen <= STALE_MS } }

    fun allow(device: String) {
        val a = synchronized(asking) { asking.firstOrNull { it.device == device }?.also { asking.remove(it) } }
        a?.let { store.addPeer(it.device, it.secret) }
        onChange()
    }

    fun deny(device: String) { synchronized(asking) { asking.removeAll { it.device == device } }; onChange() }

    fun conflicted(now: Long? = null): Set<String> = synchronized(asking) { conflicts.filterValues { now == null || now - it <= CONFLICT_MS }.keys.toSet() }

    fun asked(): List<Asking> = synchronized(asking) { asking.toList() }

    fun dismiss(device: String) { synchronized(asking) { conflicts.remove(device) }; onChange() }


    private class HttpError(val status: Int) : Exception()

    private fun handle(c: Socket) {
        if (!c.inetAddress.let { it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress }) return
        c.soTimeout = minOf(30_000L, deadlineMs).toInt()
        var deadline = System.nanoTime() + deadlineMs * 1_000_000
        var bodyRead = false
        var range: String? = null
        var drain = 256 * 1024L
        val input = c.getInputStream().buffered()
        val a = try {
            val path = line(input, deadline).split(" ").getOrNull(1) ?: ""
            val headers = HashMap<String, String>()
            while (true) {
                val h = line(input, deadline)
                if (h.isEmpty()) break
                if (headers.size >= MAX_HEADERS) throw HttpError(431)
                headers[h.substringBefore(':').trim().lowercase()] = h.substringAfter(':').trim()
            }
            range = headers["range"]
            val gated = gate(path)
            val routed = routes.containsKey(path.substringBefore('?'))
            val length = headers["content-length"]?.toLongOrNull() ?: 0L
            if (length in 1..MAX_BODY) { deadline += (length shr 20) * perMiBMs * 1_000_000; drain = length }
            when {
                gated != null -> gated
                length < 0 -> Reply(400, ByteArray(0))
                length > MAX_BODY -> Reply(413, ByteArray(0))
                path == "/pair" && length > MAX_PAIR_BODY -> Reply(413, ByteArray(0))
                routed && length > (limits[path.substringBefore('?')] ?: MAX_ROUTE_BODY) -> Reply(413, ByteArray(0))
                !routed && path !in BUILT_IN -> Reply(404, ByteArray(0))
                (path == "/sync" || routed) && store.secretsOf(headers["x-device"]).isEmpty() -> Reply(403, tr(NOT_PAIRED).toByteArray())
                else -> {
                    fun body(): ByteArray? {
                        val body = ByteArray(length.toInt())
                        var n = 0
                        while (n < body.size) {
                            if (System.nanoTime() > deadline) return null
                            val r = input.read(body, n, body.size - n); if (r < 0) break; n += r
                        }
                        bodyRead = true
                        return body
                    }
                    if (routed) routeAnswer(path, headers["x-device"], headers["x-sig"], body() ?: return, c.inetAddress.hostAddress)
                    else synchronized(serial) { deadline = System.nanoTime() + deadlineMs * 1_000_000 + (length shr 20) * perMiBMs * 1_000_000; answer(path, headers["x-device"], headers["x-sig"], body() ?: return, c.inetAddress.hostAddress) }
                }
            }
        } catch (e: HttpError) { Reply(e.status, ByteArray(0)) }
        val out = c.getOutputStream()
        if (a.file != null && a.status == 200) return sendFile(c, out, a.file, range)
        if (a.open != null && a.status == 200) return pump(c, out) { a.open(range) }
        out.write(("HTTP/1.1 ${a.status} X\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${a.body.size}\r\n" +
            (a.sig?.let { "X-Sig: $it\r\n" } ?: "") + "Connection: close\r\n\r\n").toByteArray())
        out.write(a.body)
        out.flush()
        if (!bodyRead) runCatching {
            c.shutdownOutput()
            val end = System.nanoTime() + (DRAIN_MS + (drain shr 20) * perMiBMs) * 1_000_000
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (total < drain) {
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0) break
                c.soTimeout = left.toInt()
                val r = input.read(buf); if (r < 0) break; total += r
            }
        }
    }

    private fun routeAnswer(path: String, device: String?, sig: String?, body: ByteArray, from: String): Reply {
        val secrets = store.secretsOf(device)
        val secret = secrets.firstOrNull { PeerSync.verify(it, PeerSync.routeBytes(path, body), sig) }
            ?: return Reply(403, tr(if (secrets.isEmpty()) NOT_PAIRED else WRONG_SIG).toByteArray())
        store.seen(device!!, from)
        val bare = path.substringBefore('?')
        val query = runCatching {
            path.substringAfter('?', "").split('&').filter { it.isNotEmpty() }
                .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
        }.getOrNull() ?: return Reply(400, ByteArray(0))
        val r =runCatching { routes.getValue(bare)(Call(device, bare, query, body, from)) }.getOrElse { Reply(422, (it.message ?: it.toString()).toByteArray()) }
        return if (r.file != null || r.open != null) r else Reply(r.status, r.body, PeerSync.sign(secret, r.body))
    }

    private fun sendFile(c: Socket, out: OutputStream, f: File, range: String?) {
        fun empty(status: Int, extra: String = "") { out.write("HTTP/1.1 $status X\r\n${extra}Content-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush() }
        if (!f.isFile) return empty(404)
        val total = f.length()
        val m = range?.let { Regex("bytes=(\\d*)-(\\d*)").matchEntire(it.trim()) }
        val a = m?.groupValues?.get(1)?.toLongOrNull()
        val b = m?.groupValues?.get(2)?.toLongOrNull()
        val (from, to) = when {
            range == null -> 0L to total - 1
            m == null || m.groupValues[1].isNotEmpty() && a == null || m.groupValues[2].isNotEmpty() && b == null -> -1L to -1L
            a == null -> if (b == null) -1L to -1L else (total - b).coerceAtLeast(0L) to total - 1
            else -> a to minOf(b ?: Long.MAX_VALUE, total - 1)
        }
        if (range != null && (from < 0 || from > to)) return empty(416, "Content-Range: bytes */$total\r\n")
        val len = maxOf(0L, to - from + 1)
        pump(c, out) {
            Upstream(if (range == null) 200 else 206, len, if (range == null) null else "bytes $from-$to/$total", f.inputStream().also { it.channel.position(from) })
        }
    }

    private fun pump(c: Socket, out: OutputStream, open: () -> Upstream) {
        fun empty(status: Int) { out.write("HTTP/1.1 $status X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush() }
        if (streams.incrementAndGet() > MAX_STREAMS) { streams.decrementAndGet(); return empty(503) }
        val moved = AtomicLong(System.nanoTime())
        val input = java.util.concurrent.atomic.AtomicReference<InputStream?>()
        val dog = thread(isDaemon = true, name = "kumahon-hub-stuck") {
            runCatching { while (true) { Thread.sleep(5_000); if (System.nanoTime() - moved.get() > STUCK_MS * 1_000_000) { c.close(); input.get()?.close(); break } } }
        }
        try {
            val up = runCatching(open).getOrElse { return empty(502) }
            input.set(up.input)
            up.input.use { inp ->
                moved.set(System.nanoTime())
                out.write(("HTTP/1.1 ${up.status} X\r\n" + (up.contentRange?.let { "Content-Range: $it\r\n" } ?: "") +
                    "Content-Type: application/octet-stream\r\nAccept-Ranges: bytes\r\n" + (if (up.length >= 0) "Content-Length: ${up.length}\r\n" else "") +
                    "Connection: close\r\n\r\n").toByteArray())
                val buf = ByteArray(64 * 1024)
                var left = if (up.length >= 0) up.length else Long.MAX_VALUE
                while (left > 0) {
                    val r = inp.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (r < 0) break
                    out.write(buf, 0, r); left -= r; moved.set(System.nanoTime())
                }
                out.flush()
            }
        } finally { dog.interrupt(); streams.decrementAndGet() }
    }

    private fun line(input: InputStream, deadline: Long): String {
        val b = ByteArrayOutputStream()
        while (true) {
            if (System.nanoTime() > deadline) throw java.net.SocketTimeoutException("request too slow")
            val ch = input.read()
            if (ch < 0 || ch == '\n'.code) break
            if (ch != '\r'.code) b.write(ch)
            if (b.size() > MAX_LINE) throw HttpError(431)
        }
        return b.toString(Charsets.UTF_8)
    }

    private fun answer(path: String, device: String?, sig: String?, body: ByteArray, from: String): Reply = when (path) {
        "/pair" -> JSONObject(String(body, Charsets.UTF_8)).let { pair(it.getString("device"), it.getString("secret"), it.optString("pub")) }
        "/sync" -> {
            val secrets = store.secretsOf(device)
            val secret = secrets.firstOrNull { PeerSync.verify(it, body, sig) }
            when {
                secrets.isEmpty() -> Reply(403, tr(NOT_PAIRED).toByteArray())
                secret == null -> Reply(403, tr(WRONG_SIG).toByteArray())
                else -> runCatching {
                    store.seen(device!!, from)
                    val t0 = System.nanoTime()
                    val req = JSONObject(String(body, Charsets.UTF_8))
                    val t1 = System.nanoTime()
                    val merged = (merger ?: { r: JSONObject -> store.merge(r) })(req).also { cards?.merge(req, it) }
                    val t2 = System.nanoTime()
                    val out = merged.toString().toByteArray(Charsets.UTF_8)
                    if (!partsLogged) { partsLogged = true; log("hub: answer parts KB · " + merged.keys().asSequence().map { k -> k to merged.opt(k).toString().length / 1024 }.sortedByDescending { it.second }.joinToString { (k, kb) -> "$k $kb" }) }
                    val t3 = System.nanoTime()
                    store.confirm(device, secret)
                    fun ms(a: Long, b: Long) = (b - a) / 1_000_000
                    log("hub: synced $device · ${body.size / 1024} KB in, ${out.size / 1024} KB out · parse ${ms(t0, t1)}, merge ${ms(t1, t2)}, write ${ms(t2, t3)} ms")
                    Reply(200, out, PeerSync.sign(secret, out))
                }.getOrElse { Reply(422, (it.message ?: it.toString()).toByteArray()) }
            }
        }
        "/setup" -> setup?.invoke(device, store.secretsOf(device), sig, body) ?: Reply(404, ByteArray(0))
        else -> Reply(404, ByteArray(0))
    }

    fun pair(who: String, secret: String, pub: String, now: Long = System.currentTimeMillis()): Reply = pairing(who, secret, pub, now).also { onChange() }

    private fun pairing(who: String, secret: String, pub: String, now: Long): Reply {
        if (who == store.hubName) return Reply(403, tr("That name is this hub's.").toByteArray())
        if (who.length > MAX_DEVICE) return Reply(400, "Device name too long.".toByteArray())
        val reply = JSONObject().put("device", store.hubName).put("setup", setup != null).apply { store.app?.let { put("app", it) } }
            .put("caps", org.json.JSONArray(kumahub.srs.SyncProtocol.CAPS)).toString().toByteArray()
        if (secret in store.secretsOf(who)) return Reply(200, reply)
        val ask = synchronized(asking) {
            asking.removeAll { now - it.seen > DEAD_MS }
            if (conflicts[who]?.let { now - it > CONFLICT_MS } == true) conflicts.remove(who)
            if (who in conflicts) return Reply(409, TWO.toByteArray())
            val old = asking.firstOrNull { it.device == who }
            if (old == null && asking.size >= MAX_ASKING) return Reply(409, tr("Too many devices asking: try again in a minute.").toByteArray())
            val code = if (setup != null) PeerSync.code(secret, pub) else PeerSync.code(secret)
            if (old != null && (old.secret != secret || old.pub != pub)) {
                asking.remove(old)
                if (now - old.seen <= STALE_MS || code == old.code) { conflicts[who] = now; return Reply(409, TWO.toByteArray()) }
            }
            (asking.firstOrNull { it.device == who } ?: Asking(who, secret, pub, code).also { asking.add(it) }).also { it.seen = now }
        }
        onPairRequest(ask.device, ask.code)
        return Reply(if (secret in store.secretsOf(who)) 200 else 202, reply)
    }
}
