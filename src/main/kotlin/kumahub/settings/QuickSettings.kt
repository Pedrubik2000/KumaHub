package kumahub.settings

import kumahub.srs.PeerPrefs
import kumahub.srs.PeerSync
import kumahub.srs.hub.HubStore
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object QuickSettings {
    const val SINCE = "quick_since"
    private const val CONNECT_MS = 3_000
    private const val READ_MS = 5_000

    fun request(device: String, settings: JSONObject, since: JSONObject?): JSONObject =
        JSONObject().put("format", HubStore.FORMAT).put("device", device).put(SettingsSync.PART, settings).apply { since?.let { put("since", it) } }

    fun exchange(
        hub: String, device: String, saved: String?, save: (String?) -> Unit,
        out: () -> JSONObject, into: (JSONObject) -> Unit, post: (ByteArray) -> ByteArray?,
    ): Boolean = runCatching {
        val since = saved?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { it.optString("hub") == hub }
        val body = request(device, out(), since?.let { s -> JSONObject().apply { for (k in listOf("epoch", "seq", "parts")) s.opt(k)?.let { put(k, it) } } })
        val answer = post(body.toString().toByteArray(Charsets.UTF_8))?.let { JSONObject(String(it, Charsets.UTF_8)) } ?: return false
        answer.optJSONObject(SettingsSync.PART)?.let(into)
        save(answer.optJSONObject("seq")?.let { s ->
            JSONObject().put("hub", hub).put("epoch", s.optString("epoch")).put("seq", s.optLong("top")).put("parts", answer.optJSONObject("parts") ?: JSONObject()).toString()
        })
        true
    }.getOrDefault(false)

    fun run(prefs: PeerPrefs, out: () -> JSONObject, into: (JSONObject) -> Unit, lock: Any): Boolean = synchronized(lock) {
        if (prefs.get(PeerSync.PAIRED) != "true") return false
        val hub = prefs.get(PeerSync.HUB)?.ifBlank { null } ?: PeerSync.DEFAULT_HUB
        val secret = prefs.get(PeerSync.SECRET)?.ifBlank { null } ?: return false
        val device = prefs.get(PeerSync.DEVICE_NAME)?.ifBlank { null } ?: return false
        exchange(hub, device, prefs.get(SINCE), { prefs.put(SINCE, it) }, out, into) { http(hub, device, secret, it) }
    }

    fun http(hub: String, device: String, secret: String, body: ByteArray): ByteArray? = (URL("http://${hub.trim()}/sync").openConnection() as HttpURLConnection).run {
        try {
            connectTimeout = CONNECT_MS
            readTimeout = READ_MS
            requestMethod = "POST"
            doOutput = true
            setFixedLengthStreamingMode(body.size)
            setRequestProperty("X-Device", device)
            setRequestProperty("X-Sig", PeerSync.sign(secret, body))
            outputStream.use { it.write(body) }
            if (responseCode != 200) return null
            inputStream.use { it.readBytes() }.takeIf { PeerSync.verify(secret, it, getHeaderField("X-Sig")) }
        } finally { disconnect() }
    }

    class Gate(private val gapMs: Long = 60_000, private val now: () -> Long = System::currentTimeMillis) {
        private var last = Long.MIN_VALUE / 2

        @Synchronized fun pass(): Boolean = now().let { t -> (t - last >= gapMs).also { if (it) last = t } }
    }
}
