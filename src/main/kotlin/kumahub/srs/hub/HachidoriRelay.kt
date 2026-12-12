package kumahub.srs.hub

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL

const val HACHIDORI_PC_PORT = 8772
private val LONG = setOf("hdw_import", "hdw_add_dict", "hdw_hash_index_paged", "hdw_set_dict_order", "rename", "read", "put")

fun HubServer.relayHachidori(port: Int = HACHIDORI_PC_PORT, timeoutMs: Int = 60_000, longMs: Int = 600_000) {
    fun post(op: String, body: ByteArray, readMs: Int): HttpURLConnection =
        (URL("http://127.0.0.1:$port/hd/$op").openConnection() as HttpURLConnection).apply {
            connectTimeout = 2_000; readTimeout = readMs; requestMethod = "POST"; doOutput = true
            try { outputStream.use { it.write(body) } } catch (e: java.io.IOException) { disconnect(); throw e }
        }
    route("/hd/call", HubServer.MAX_BODY) { c ->
        val long = runCatching { JSONObject(String(c.body, Charsets.UTF_8)).let { it.optString("fn") in LONG || it.optString("op") in LONG } }.getOrDefault(false)
        val u = try { post("call", c.body, if (long) longMs else timeoutMs) } catch (e: java.io.IOException) { return@route HubServer.Reply(502, "PC app not answering on $port".toByteArray()) }
        try {
            val code = u.responseCode
            val bytes = (if (code < 400) u.inputStream else u.errorStream)?.use { s ->
                s.readNBytes(HubServer.MAX_BODY + 1).also { if (it.size > HubServer.MAX_BODY) return@route HubServer.Reply(502, "PC answer too large".toByteArray()) }
            } ?: ByteArray(0)
            HubServer.Reply(code, bytes)
        } catch (e: java.io.IOException) {
            HubServer.Reply(502, "PC app not answering on $port".toByteArray())
        } finally { u.disconnect() }
    }
    route("/hd/stream") { c ->
        HubServer.Reply(200, ByteArray(0), open = { _ ->
            val u = post("stream", c.body, timeoutMs)
            val code = runCatching { u.responseCode }.getOrElse { u.disconnect(); throw it }
            if (code >= 400) { u.errorStream?.close(); u.disconnect() }
            HubServer.Upstream(code, if (code < 400) u.contentLengthLong else 0, null, if (code < 400) u.inputStream else ByteArrayInputStream(ByteArray(0)))
        })
    }
}
