package kumahub.srs

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI

class SignedDownloadTest {
    @TempDir lateinit var dir: File
    private val data = ByteArray(200_000) { (it % 251).toByte() }
    private var refuse = 0
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/f") { x ->
            if (refuse != 0) { x.sendResponseHeaders(refuse, -1); x.close(); return@createContext }
            val from = x.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
            if (from >= data.size) {
                x.responseHeaders.add("Content-Range", "bytes */${data.size}")
                x.sendResponseHeaders(416, -1)
            } else if (from > 0) {
                x.responseHeaders.add("Content-Range", "bytes $from-${data.size - 1}/${data.size}")
                x.sendResponseHeaders(206, (data.size - from).toLong())
                x.responseBody.use { it.write(data, from, data.size - from) }
            } else {
                x.sendResponseHeaders(200, data.size.toLong())
                x.responseBody.use { it.write(data) }
            }
            x.close()
        }
        start()
    }

    @AfterEach fun stop() = server.stop(0)

    private fun open(from: Long): HttpURLConnection =
        (URI("http://127.0.0.1:${server.address.port}/f").toURL().openConnection() as HttpURLConnection).apply {
            if (from > 0) setRequestProperty("Range", "bytes=$from-")
        }

    @Test fun wholeFile() {
        val part = File(dir, "a.part")
        assertEquals(SignedDownload.Result.Done, SignedDownload.fetch(part, 3, open = ::open))
        assertArrayEquals(data, part.readBytes())
    }

    @Test fun resumesAPartialFile() {
        val part = File(dir, "b.part").apply { writeBytes(data.copyOf(70_000)) }
        assertEquals(SignedDownload.Result.Done, SignedDownload.fetch(part, 3, open = ::open))
        assertArrayEquals(data, part.readBytes())
    }

    @Test fun aCompleteFileAnswers416AndIsDone() {
        val part = File(dir, "c.part").apply { writeBytes(data) }
        assertEquals(SignedDownload.Result.Done, SignedDownload.fetch(part, 3, open = ::open))
    }

    @Test fun aRefusalIsReturned() {
        refuse = 403
        assertEquals(SignedDownload.Result.Refused(403), SignedDownload.fetch(File(dir, "d.part"), 3, open = ::open))
    }
}
