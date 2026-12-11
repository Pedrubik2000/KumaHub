package kumahub.srs.hub

import java.net.HttpURLConnection
import java.net.URL

const val HACHIDORI_PC_PORT = 8772
val HACHIDORI_OPS = listOf("call", "media", "state")

fun HubServer.relayHachidori(port: Int = HACHIDORI_PC_PORT, timeoutMs: Int = 30_000) {
    for (op in HACHIDORI_OPS) route("/hd/$op") { c ->
        val u = URL("http://127.0.0.1:$port/hd/$op").openConnection() as HttpURLConnection
        u.connectTimeout = 2_000; u.readTimeout = timeoutMs; u.requestMethod = "POST"; u.doOutput = true
        try {
            u.outputStream.use { it.write(c.body) }
            val code = u.responseCode
            val bytes = (if (code < 400) u.inputStream else u.errorStream)?.use { s ->
                s.readNBytes(HubServer.MAX_BODY + 1).also { if (it.size > HubServer.MAX_BODY) return@route HubServer.Reply(502, "PC answer too large".toByteArray()) }
            } ?: ByteArray(0)
            HubServer.Reply(code, bytes)
        } catch (e: java.io.IOException) {
            HubServer.Reply(502, "PC app not answering on $port".toByteArray())
        } finally { u.disconnect() }
    }
}
