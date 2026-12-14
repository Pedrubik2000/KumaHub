package kumahub.torrent

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class TorrSrvException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class Magnet(val hash: String, val trackers: List<String>) {
    fun uri(): String = "magnet:?xt=urn:btih:$hash" + trackers.joinToString("") { "&tr=" + URLEncoder.encode(it, "UTF-8") }

    companion object {
        private val HEX = Regex("^[0-9a-fA-F]{40}$")

        fun parse(magnet: String): Magnet? {
            if (!magnet.startsWith("magnet:?")) return null
            val pairs = magnet.removePrefix("magnet:?").split('&').filter { '=' in it }
                .map { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val hash = pairs.firstOrNull { it.first == "xt" && it.second.startsWith("urn:btih:") }?.second?.removePrefix("urn:btih:")
                ?.takeIf { HEX.matches(it) }?.lowercase() ?: return null
            return Magnet(hash, pairs.filter { it.first == "tr" }.map { it.second })
        }
    }
}

class TorrSrv private constructor(private val process: Process, val port: Int, private val token: String, private val dir: File) {
    val alive: Boolean get() = process.isAlive

    fun status(files: Boolean = false): JSONObject {
        val c = URI("http://127.0.0.1:$port/status" + if (files) "?files=1" else "").toURL().openConnection() as HttpURLConnection
        c.setRequestProperty("X-Token", token)
        c.connectTimeout = TIMEOUT_MS
        c.readTimeout = TIMEOUT_MS
        try {
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
    }

    fun url(index: Int, readAhead: Long = 0): String =
        "http://127.0.0.1:$port/stream?idx=$index&t=$token" + if (readAhead > 0) "&ra=$readAhead" else ""

    fun stop() {
        runCatching { process.outputStream.close() }
        if (!process.waitFor(STOP_S, TimeUnit.SECONDS)) {
            process.destroy()
            process.waitFor(STOP_S, TimeUnit.SECONDS)
        }
        dir.deleteRecursively()
    }

    companion object {
        private const val TIMEOUT_MS = 2000
        private const val STOP_S = 3L
        private const val PORT_WAIT_S = 10L

        fun port(firstLine: String): Int? = firstLine.trim().removePrefix("PORT ").trim().toIntOrNull()

        fun start(binary: File, dir: File, hash: String, trackers: List<String>, cap: Long, log: File, upload: Int = 50_000, conns: Int = 50, local: Boolean = false): TorrSrv {
            dir.mkdirs()
            val token = UUID.randomUUID().toString()
            val process = ProcessBuilder(binary.path, "-dir", dir.path, "-cap", cap.toString(), "-hash", hash, "-token", token,
                "-upload", upload.toString(), "-conns", conns.toString(), "-tr", trackers.joinToString(","), *(if (local) arrayOf("-local") else emptyArray()))
                .redirectError(log).start()
            try {
                val first = FutureTask { process.inputStream.bufferedReader().readLine().orEmpty() }
                Thread(first, "torrsrv-port").apply { isDaemon = true }.start()
                val port = port(first.get(PORT_WAIT_S, TimeUnit.SECONDS)) ?: throw TorrSrvException("torrsrv printed no port")
                return TorrSrv(process, port, token, dir)
            } catch (e: Throwable) {
                process.destroy()
                process.waitFor(PORT_WAIT_S, TimeUnit.SECONDS)
                dir.deleteRecursively()
                throw if (e is TorrSrvException) e else TorrSrvException("torrsrv did not start", e)
            }
        }
    }
}
